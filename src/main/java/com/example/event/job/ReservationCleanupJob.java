package com.example.event.job;

import com.example.event.constant.ReservationStatus;
import com.example.event.entity.Reservation;
import com.example.event.repository.ReservationRepository;
import com.example.event.service.ReservationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class ReservationCleanupJob {
    private static final int BATCH_SIZE = 100;

    private final ReservationRepository reservationRepository;
    private final ReservationService reservationService;

    @Scheduled(fixedRate = 60000)
    @SchedulerLock(name = "reservationCleanupJob", lockAtMostFor = "PT5M", lockAtLeastFor = "PT30S")
    @Transactional
    public void cleanupExpiredReservations() {
        LocalDateTime now = LocalDateTime.now();
        List<Reservation> reservations = reservationRepository.findAllByStatusInAndExpiresAtBefore(
                List.of(ReservationStatus.PENDING, ReservationStatus.WAITING_INVENTORY),
                now,
                PageRequest.of(0, BATCH_SIZE, Sort.by(Sort.Order.asc("expiresAt"), Sort.Order.asc("id"))));
        if (reservations.isEmpty()) {
            return;
        }

        log.info("[RESERVATION-CLEANUP] Phát hiện {} đơn hàng hết hạn trong batch", reservations.size());
        for (Reservation reservation : reservations) {
            try {
                reservationService.releaseReservationResources(
                        reservation, now, ReservationStatus.EXPIRED, "cleanup");
            } catch (Exception e) {
                log.error("[RESERVATION-CLEANUP] Lỗi khi giải phóng đơn hàng {}: {}", reservation.getId(),
                        e.getMessage(), e);
            }
        }
    }
}
