package com.example.event.consumer;

import com.example.event.config.RedisStreamConfig;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.constant.ReservationStatus;
import com.example.event.dto.SeatSocketDTO;
import com.example.event.entity.Reservation;
import com.example.event.entity.ReservationItem;
import com.example.event.exception.AppException;
import com.example.event.repository.ReservationRepository;
import com.example.event.repository.SeatRepository;
import com.example.event.repository.TicketTierRepository;
import com.example.event.repository.TicketTypeRepository;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.DistributedLockService;
import com.example.event.service.LockService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.stream.StreamListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationInventoryConsumer
        implements StreamListener<String, MapRecord<String, String, String>> {

    private final StringRedisTemplate stringRedisTemplate;
    private final ConsumerIdempotencyService consumerIdempotencyService;
    private final DistributedLockService distributedLockService;
    private final TransactionTemplate transactionTemplate;
    private final ReservationRepository reservationRepository;
    private final TicketTypeRepository ticketTypeRepository;
    private final TicketTierRepository ticketTierRepository;
    private final SeatRepository seatRepository;
    private final LockService lockService;
    private final SimpMessagingTemplate messagingTemplate;

    private static final String CONSUMER_GROUP = "RESERVATION_INVENTORY";
    private static final String CONSUMER_ACTOR = "inventory-consumer";
    private static final String RESERVATION_LOCK_KEY_FORMAT = "RESERVATION_LOCK:%s";
    private static final long RESERVATION_LOCK_WAIT_SECONDS = 2L;
    private static final long RESERVATION_LOCK_LEASE_SECONDS = 10L;
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration COMPLETED_TTL = Duration.ofDays(7);

    @Override
    public void onMessage(MapRecord<String, String, String> record) {
        String recordId = record.getId().getValue();
        Map<String, String> value = record.getValue();

        if ("1".equals(value.get("_init"))) {
            ack(record);
            return;
        }

        String reservationId = value.get("reservationId");
        String outboxId = value.get("_outboxId");
        if (reservationId == null || reservationId.isBlank() || outboxId == null || outboxId.isBlank()) {
            log.error("[RESERVATION-CONSUMER] Thiếu reservationId hoặc _outboxId trong record={}, tiến hành ACK để bỏ qua.",
                    recordId);
            ack(record);
            return;
        }

        try {
            IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                    CONSUMER_GROUP,
                    outboxId,
                    LOCK_TIMEOUT,
                    COMPLETED_TTL,
                    () -> processReservationInventory(reservationId));

            switch (result) {
                case EXECUTED -> {
                    ack(record);
                    log.info("[RESERVATION-CONSUMER] Xử lý xong record={}, outboxId={}, reservationId={}",
                            recordId, outboxId, reservationId);
                }
                case ALREADY_COMPLETED -> {
                    log.info("[RESERVATION-CONSUMER] Reservation {} (outboxId={}) đã xử lý trước đó. ACK record={}",
                            reservationId, outboxId, recordId);
                    ack(record);
                }
                case IN_PROGRESS -> log.warn(
                        "[RESERVATION-CONSUMER] Reservation {} (outboxId={}) đang được worker khác xử lý. Bỏ qua record={}",
                        reservationId, outboxId, recordId);
            }
        } catch (Exception e) {
            log.error("[RESERVATION-CONSUMER] Xử lý thất bại record={}, reservationId={}: {}",
                    recordId, reservationId, e.getMessage(), e);
        }
    }

    private void processReservationInventory(String reservationId) {
        String lockKey = String.format(RESERVATION_LOCK_KEY_FORMAT, reservationId);
        distributedLockService.executeWithLock(
                lockKey,
                RESERVATION_LOCK_WAIT_SECONDS,
                RESERVATION_LOCK_LEASE_SECONDS,
                ErrorCode.RESERVATION_LOCK_FAILED,
                () -> {
                    try {
                        ConfirmOutcome outcome = transactionTemplate.execute(
                                status -> confirmInventoryInTransaction(reservationId));
                        if (outcome != null && outcome.confirmed()) {
                            publishConfirmedNotifications(reservationId, outcome);
                        }
                    } catch (AppException ex) {
                        ReservationStatus targetStatus = mapRejectionStatus(ex.getErrorCode());
                        if (targetStatus == null) {
                            throw ex;
                        }
                        String reason = ex.getMessage() != null ? ex.getMessage() : ex.getErrorCode().getMessage();
                        log.warn("[RESERVATION-CONSUMER] Từ chối reservation {} ({}): {}",
                                reservationId, ex.getErrorCode(), reason);
                        handleRejection(reservationId, targetStatus, reason);
                    }
                    return null;
                });
    }

    private ConfirmOutcome confirmInventoryInTransaction(String reservationId) {
        Reservation reservation = reservationRepository.findReservationByIdForUpdate(reservationId);
        if (reservation == null || reservation.getDeletedAt() != null) {
            log.warn("[RESERVATION-CONSUMER] Không tìm thấy reservation {}", reservationId);
            return ConfirmOutcome.skipped();
        }
        if (reservation.getStatus() != ReservationStatus.WAITING_INVENTORY) {
            log.info("[RESERVATION-CONSUMER] Reservation {} đang ở trạng thái {}, bỏ qua trừ kho.",
                    reservationId, reservation.getStatus());
            return ConfirmOutcome.skipped();
        }

        LocalDateTime now = LocalDateTime.now();
        if (reservation.getExpiresAt() != null && now.isAfter(reservation.getExpiresAt())) {
            throw new AppException(ErrorCode.RESERVATION_EXPIRED);
        }

        List<ReservationItem> items = new ArrayList<>(reservation.getItems());
        Map<String, Integer> typeQtyMap = new TreeMap<>();
        Map<String, Integer> tierQtyMap = new TreeMap<>();
        List<String> seatIds = new ArrayList<>();
        List<String> seatCodes = new ArrayList<>();

        for (ReservationItem item : items) {
            typeQtyMap.merge(item.getTicketType().getId(), item.getQuantity(), Integer::sum);
            tierQtyMap.merge(item.getTicketTier().getId(), item.getQuantity(), Integer::sum);
            if (item.getSeat() != null) {
                seatIds.add(item.getSeat().getId());
                seatCodes.add(item.getSeatCode());
            }
        }

        for (Map.Entry<String, Integer> entry : typeQtyMap.entrySet()) {
            int updated = ticketTypeRepository.incrementReservedQuantity(
                    entry.getKey(), entry.getValue(), now, CONSUMER_ACTOR);
            if (updated == 0) {
                throw new AppException(ErrorCode.TICKET_TYPE_SOLD_OUT,
                        "Loại vé bạn chọn đã hết chỗ, vui lòng chọn loại khác.");
            }
        }

        for (Map.Entry<String, Integer> entry : tierQtyMap.entrySet()) {
            int updated = ticketTierRepository.incrementReservedQuantity(
                    entry.getKey(), entry.getValue(), now, CONSUMER_ACTOR);
            if (updated == 0) {
                throw new AppException(ErrorCode.TICKET_TIER_SOLD_OUT,
                        "Hạng vé bạn chọn đã hết chỗ, vui lòng chọn hạng vé khác.");
            }
        }

        String userId = reservation.getUser() != null ? reservation.getUser().getId() : null;
        if (!seatIds.isEmpty()) {
            int heldSeats = seatRepository.holdSeats(seatIds, userId, reservation.getExpiresAt(), now);
            if (heldSeats != seatIds.size()) {
                throw new AppException(ErrorCode.SEAT_ALREADY_RESERVED);
            }
        }

        reservation.setStatus(ReservationStatus.PENDING);
        reservation.setUpdatedBy(CONSUMER_ACTOR);
        reservation.setUpdatedAt(now);
        reservationRepository.save(reservation);

        String showId = reservation.getShow() != null ? reservation.getShow().getId() : null;
        return ConfirmOutcome.confirmed(showId, userId, reservation.getCode(), seatCodes);
    }

    private void handleRejection(String reservationId, ReservationStatus targetStatus, String reason) {
        ReleasePayload releasePayload = transactionTemplate.execute(status -> {
            Reservation reservation = reservationRepository.findReservationByIdForUpdate(reservationId);
            if (reservation == null || reservation.getStatus() != ReservationStatus.WAITING_INVENTORY) {
                return null;
            }
            String showId = reservation.getShow() != null ? reservation.getShow().getId() : null;
            List<ReservationItem> items = new ArrayList<>(reservation.getItems());
            List<ReservationItem> seatedItems = items.stream()
                    .filter(item -> item.getSeat() != null)
                    .toList();
            List<ReservationItem> unassignedItems = items.stream()
                    .filter(item -> item.getSeat() == null)
                    .toList();

            reservation.setStatus(targetStatus);
            reservation.setUpdatedBy(CONSUMER_ACTOR);
            reservation.setUpdatedAt(LocalDateTime.now());
            reservationRepository.save(reservation);

            return new ReleasePayload(showId, reservation.getCode(), reservation.getLockToken(), seatedItems,
                    unassignedItems);
        });

        if (releasePayload != null && releasePayload.showId() != null) {
            if (!releasePayload.seatedItems().isEmpty()) {
                lockService.unlockSeatsReservationItem(
                        releasePayload.showId(), releasePayload.seatedItems(), releasePayload.lockToken());
            }
            if (!releasePayload.unassignedItems().isEmpty()) {
                lockService.releaseUnassignedReservationItem(
                        releasePayload.showId(), releasePayload.unassignedItems());
            }
            publishStatusNotification(reservationId, releasePayload.code(), targetStatus, reason);
        }
    }

    private void publishConfirmedNotifications(String reservationId, ConfirmOutcome outcome) {
        if (outcome.showId() != null && outcome.seatCodes() != null && !outcome.seatCodes().isEmpty()) {
            SeatSocketDTO seatSocketDTO = SeatSocketDTO.builder()
                    .action("HOLD")
                    .userId(outcome.userId())
                    .seatCodes(outcome.seatCodes())
                    .build();
            messagingTemplate.convertAndSend("/topic/show/" + outcome.showId() + "/seats", seatSocketDTO);
        }
        publishStatusNotification(
                reservationId,
                outcome.code(),
                ReservationStatus.PENDING,
                "Đơn đặt chỗ đã sẵn sàng thanh toán.");
    }

    private void publishStatusNotification(
            String reservationId,
            String code,
            ReservationStatus status,
            String message) {
        Map<String, String> payload = new HashMap<>();
        payload.put("reservationId", reservationId);
        payload.put("code", code != null ? code : "");
        payload.put("status", status.name());
        payload.put("message", message);
        messagingTemplate.convertAndSend("/topic/reservations/" + reservationId + "/status", payload);
    }

    private void ack(MapRecord<String, String, String> record) {
        stringRedisTemplate.opsForStream().acknowledge(
                RedisStreamConfig.RESERVATION_INVENTORY_STREAM_KEY,
                RedisStreamConfig.RESERVATION_INVENTORY_GROUP_NAME,
                record.getId());
    }

    private ReservationStatus mapRejectionStatus(ErrorCode errorCode) {
        if (errorCode == null) {
            return null;
        }
        return switch (errorCode) {
            case RESERVATION_EXPIRED -> ReservationStatus.EXPIRED;
            case TICKET_TYPE_SOLD_OUT, TICKET_TIER_SOLD_OUT, SEAT_ALREADY_RESERVED -> ReservationStatus.FAILED;
            default -> null;
        };
    }

    private record ConfirmOutcome(boolean confirmed, String showId, String userId, String code,
            List<String> seatCodes) {
        private static ConfirmOutcome skipped() {
            return new ConfirmOutcome(false, null, null, null, List.of());
        }

        private static ConfirmOutcome confirmed(String showId, String userId, String code, List<String> seatCodes) {
            return new ConfirmOutcome(true, showId, userId, code, seatCodes);
        }
    }

    private record ReleasePayload(String showId, String code, String lockToken,
            List<ReservationItem> seatedItems, List<ReservationItem> unassignedItems) {
    }
}
