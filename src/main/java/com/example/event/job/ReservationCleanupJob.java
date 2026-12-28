package com.example.event.job;

import com.example.event.constant.ErrorCode;
import com.example.event.constant.ReservationStatus;
import com.example.event.exception.AppException;
import com.example.event.repository.ReservationRepository;
import com.example.event.service.DistributedLockService;
import com.example.event.service.ReservationService;
import com.example.event.service.ReservationTimeoutScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class ReservationCleanupJob {
    private static final int BATCH_SIZE = 100;
    private static final long FALLBACK_GRACE_MINUTES = 2L;
    private static final String RESERVATION_LOCK_KEY_FORMAT = "RESERVATION_LOCK:%s";
    private static final long LOCK_WAIT_SECONDS = 0L;
    private static final long LOCK_LEASE_SECONDS = 10L;

    private final ReservationRepository reservationRepository;
    private final ReservationService reservationService;
    private final DistributedLockService distributedLockService;
    private final ReservationTimeoutScheduleService reservationTimeoutScheduleService;

    /**
     * Job quét vét định kỳ mỗi 5 phút để giải phóng các đơn quá hạn > 2 phút bị sót
     * nếu Redis ZSET hoặc Kafka timeout gặp sự cố.
     */
    @Scheduled(fixedDelay = 300000)
    @SchedulerLock(name = "reservationCleanupJob", lockAtMostFor = "PT5M", lockAtLeastFor = "PT30S")
    public void cleanupExpiredReservations() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime cutoff = now.minusMinutes(FALLBACK_GRACE_MINUTES);
        List<String> reservationIds = reservationRepository.findExpiredReservationIds(
                List.of(ReservationStatus.PENDING, ReservationStatus.WAITING_INVENTORY),
                cutoff,
                PageRequest.of(0, BATCH_SIZE));
        if (reservationIds.isEmpty()) {
            return;
        }

        log.info("[RESERVATION-CLEANUP] Fallback phát hiện {} đơn hàng quá hạn chưa giải phóng",
                reservationIds.size());
        for (String reservationId : reservationIds) {
            String lockKey = String.format(RESERVATION_LOCK_KEY_FORMAT, reservationId);
            try {
                distributedLockService.executeWithLock(
                        lockKey,
                        LOCK_WAIT_SECONDS,
                        LOCK_LEASE_SECONDS,
                        ErrorCode.RESERVATION_LOCK_FAILED,
                        () -> reservationService.releaseReservationResources(
                                reservationId, now, ReservationStatus.EXPIRED, "cleanup"));
                reservationTimeoutScheduleService.remove(reservationId);
            } catch (AppException e) {
                if (e.getErrorCode() == ErrorCode.RESERVATION_LOCK_FAILED) {
                    log.debug("[RESERVATION-CLEANUP] Đơn hàng {} đang được xử lý bởi luồng khác, bỏ qua lượt này",
                            reservationId);
                } else {
                    log.error("[RESERVATION-CLEANUP] Lỗi nghiệp vụ khi giải phóng đơn hàng {}: {}",
                            reservationId, e.getMessage(), e);
                }
            } catch (Exception e) {
                log.error("[RESERVATION-CLEANUP] Lỗi khi giải phóng đơn hàng {}: {}",
                        reservationId, e.getMessage(), e);
            }
        }
    }
}
