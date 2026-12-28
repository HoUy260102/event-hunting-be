package com.example.event.job;

import com.example.event.constant.ErrorCode;
import com.example.event.constant.ReservationStatus;
import com.example.event.exception.AppException;
import com.example.event.repository.ReservationRepository;
import com.example.event.service.DistributedLockService;
import com.example.event.service.ReservationService;
import com.example.event.service.ReservationTimeoutScheduleService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReservationCleanupJobTest {

    @Mock
    private ReservationRepository reservationRepository;

    @Mock
    private ReservationService reservationService;

    @Mock
    private DistributedLockService distributedLockService;

    @Mock
    private ReservationTimeoutScheduleService reservationTimeoutScheduleService;

    @InjectMocks
    private ReservationCleanupJob cleanupJob;

    @Test
    @DisplayName("Fallback job should release overdue reservations with lock and clean ZSET")
    void cleanupExpiredReservations_OverdueItems_ReleasesAndRemovesFromZSet() {
        when(reservationRepository.findExpiredReservationIds(
                eq(List.of(ReservationStatus.PENDING, ReservationStatus.WAITING_INVENTORY)),
                any(LocalDateTime.class),
                any(Pageable.class)))
                .thenReturn(List.of("res-1", "res-2"));

        doThrow(new AppException(ErrorCode.RESERVATION_LOCK_FAILED))
                .doAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return null;
                })
                .when(distributedLockService)
                .executeWithLock(anyString(), eq(0L), eq(10L), eq(ErrorCode.RESERVATION_LOCK_FAILED), any(Runnable.class));

        cleanupJob.cleanupExpiredReservations();

        verify(reservationService, never()).releaseReservationResources(
                eq("res-1"), any(), any(), any());
        verify(reservationTimeoutScheduleService, never()).remove("res-1");

        verify(reservationService).releaseReservationResources(
                eq("res-2"), any(LocalDateTime.class), eq(ReservationStatus.EXPIRED), eq("cleanup"));
        verify(reservationTimeoutScheduleService).remove("res-2");
    }
}
