package com.example.event.job;

import com.example.event.constant.ReservationStatus;
import com.example.event.repository.ReservationRepository;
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

    private final ReservationRepository reservationRepository;
    private final ReservationService reservationService;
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
            try {
                reservationService.releaseReservationResources(
                        reservationId, now, ReservationStatus.EXPIRED, "cleanup");
                reservationTimeoutScheduleService.remove(reservationId);
            } catch (Exception e) {
                log.error("[RESERVATION-CLEANUP] Lỗi khi giải phóng đơn hàng {}: {}",
                        reservationId, e.getMessage(), e);
            }
        }
    }
}
