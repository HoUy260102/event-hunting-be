package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.ReservationStatus;
import com.example.event.dto.SeatSocketDTO;
import com.example.event.entity.Reservation;
import com.example.event.entity.ReservationItem;
import com.example.event.exception.AppException;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.repository.ReservationRepository;
import com.example.event.repository.SeatRepository;
import com.example.event.repository.TicketTierRepository;
import com.example.event.repository.TicketTypeRepository;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.DistributedLockService;
import com.example.event.service.LockService;
import com.example.event.service.ReservationTimeoutScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationInventoryConsumer {

    private final KafkaConsumerSupport consumerSupport;
    private final ConsumerIdempotencyService consumerIdempotencyService;
    private final DistributedLockService distributedLockService;
    private final TransactionTemplate transactionTemplate;
    private final ReservationRepository reservationRepository;
    private final TicketTypeRepository ticketTypeRepository;
    private final TicketTierRepository ticketTierRepository;
    private final SeatRepository seatRepository;
    private final LockService lockService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ReservationTimeoutScheduleService reservationTimeoutScheduleService;

    private static final String LOG_PREFIX = "[RESERVATION-CONSUMER]";
    private static final String CONSUMER_GROUP = "RESERVATION_INVENTORY";
    private static final String CONSUMER_ACTOR = "inventory-consumer";
    private static final String RESERVATION_LOCK_KEY_FORMAT = "RESERVATION_LOCK:%s";
    private static final long RESERVATION_LOCK_WAIT_SECONDS = 2L;
    private static final long RESERVATION_LOCK_LEASE_SECONDS = 10L;
    private static final Duration COMPLETED_TTL = Duration.ofDays(7);

    @RetryableTopic(attempts = "3", backoff = @Backoff(delay = 3_000, multiplier = 3.0), numPartitions = "1", concurrency = "1", replicationFactor = "1", topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE, retryTopicSuffix = "-retry", dltTopicSuffix = "-dlt", exclude = {
            NonRetryableMessageException.class, IllegalArgumentException.class, NullPointerException.class })
    @KafkaListener(topics = KafkaTopicConfig.RESERVATION_INVENTORY_TOPIC, groupId = KafkaTopicConfig.RESERVATION_INVENTORY_GROUP, concurrency = "3")
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        Map<String, String> value = consumerSupport.parsePayloadMap(record);
        String reservationId = value.get("reservationId");
        String outboxId = consumerSupport.extractOutboxId(record, value);
        if (!StringUtils.hasText(reservationId)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu reservationId");
        }
        if (!StringUtils.hasText(outboxId)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu _outboxId");
        }

        log.info("{} Bắt đầu xử lý topic={}, partition={}, offset={}, reservationId={}, outboxId={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), reservationId, outboxId);

        processReservationInventory(reservationId, outboxId);
        ack.acknowledge();
        log.info("{} Hoàn tất xử lý topic={}, partition={}, offset={}, reservationId={}, outboxId={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), reservationId, outboxId);
    }

    @DltHandler
    public void handleDlt(
            ConsumerRecord<String, String> record,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String exceptionMessage,
            Acknowledgment ack) {
        log.error("{} [DLT] Lỗi xử lý trừ kho reservation: topic={}, partition={}, offset={}, key={}, error={}, payload={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), record.key(),
                exceptionMessage, record.value());
        if (ack != null) {
            ack.acknowledge();
        }
    }

    private void processReservationInventory(String reservationId, String outboxId) {
        String lockKey = String.format(RESERVATION_LOCK_KEY_FORMAT, reservationId);
        distributedLockService.executeWithLock(
                lockKey,
                RESERVATION_LOCK_WAIT_SECONDS,
                RESERVATION_LOCK_LEASE_SECONDS,
                ErrorCode.RESERVATION_LOCK_FAILED,
                () -> executeInventoryFlow(reservationId, outboxId));
    }

    private void executeInventoryFlow(String reservationId, String outboxId) {
        try {
            ConfirmOutcome outcome = transactionTemplate.execute(
                    status -> confirmInventoryInTransaction(reservationId, outboxId));
            if (outcome != null && outcome.confirmed()) {
                publishConfirmedNotifications(reservationId, outcome);
            }
        } catch (AppException ex) {
            ReservationStatus targetStatus = mapRejectionStatus(ex.getErrorCode());
            if (targetStatus == null) {
                throw ex;
            }
            String reason = ex.getMessage() != null ? ex.getMessage() : ex.getErrorCode().getMessage();
            log.warn("{} Từ chối reservation {} ({}): {}",
                    LOG_PREFIX, reservationId, ex.getErrorCode(), reason);
            ReleasePayload releasePayload = handleRejection(reservationId, outboxId, targetStatus);
            if (releasePayload != null) {
                reservationTimeoutScheduleService.remove(reservationId);
                publishFailedNotifications(reservationId, releasePayload.code(), targetStatus, reason);
            }
        }
    }

    private ConfirmOutcome confirmInventoryInTransaction(String reservationId, String outboxId) {
        if (!consumerIdempotencyService.tryMarkCompletedInTransaction(CONSUMER_GROUP, outboxId, COMPLETED_TTL)) {
            log.info("{} Đã xử lý trước đó (outboxId={}), bỏ qua trừ kho reservation={}.",
                    LOG_PREFIX, outboxId, reservationId);
            return ConfirmOutcome.skipped();
        }

        Reservation reservation = reservationRepository.findReservationByIdForUpdate(reservationId);
        if (reservation == null || reservation.getDeletedAt() != null) {
            log.warn("{} Không tìm thấy reservation {}", LOG_PREFIX, reservationId);
            return ConfirmOutcome.skipped();
        }
        if (reservation.getStatus() != ReservationStatus.WAITING_INVENTORY) {
            log.info("{} Reservation {} đang ở trạng thái {}, bỏ qua trừ kho.",
                    LOG_PREFIX, reservationId, reservation.getStatus());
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

    private ReleasePayload handleRejection(String reservationId, String outboxId, ReservationStatus targetStatus) {
        return transactionTemplate.execute(status -> {
            if (!consumerIdempotencyService.tryMarkCompletedInTransaction(CONSUMER_GROUP, outboxId, COMPLETED_TTL)) {
                log.info("{} Đã xử lý trước đó (outboxId={}), bỏ qua từ chối reservation={}.",
                        LOG_PREFIX, outboxId, reservationId);
                return null;
            }

            Reservation reservation = reservationRepository.findReservationByIdForUpdate(reservationId);
            if (reservation == null || reservation.getStatus() != ReservationStatus.WAITING_INVENTORY) {
                return null;
            }
            String showId = reservation.getShow().getId();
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

            // Nhả khóa tạm trên Redis ở cuối transaction sau khi toàn bộ SQL đã hoàn tất
            if (!seatedItems.isEmpty()) {
                lockService.unlockSeatsReservationItem(showId, seatedItems, reservation.getLockToken());
            }
            if (!unassignedItems.isEmpty()) {
                lockService.releaseUnassignedReservationItem(showId, unassignedItems);
            }

            return new ReleasePayload(reservation.getCode());
        });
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

    private void publishFailedNotifications(
            String reservationId,
            String code,
            ReservationStatus targetStatus,
            String reason) {
        publishStatusNotification(reservationId, code, targetStatus, reason);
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

    private record ReleasePayload(String code) {
    }
}
