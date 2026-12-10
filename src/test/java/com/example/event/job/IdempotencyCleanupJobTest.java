package com.example.event.job;

import com.example.event.repository.ConsumerIdempotencyRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class IdempotencyCleanupJobTest {

    @Mock
    private ConsumerIdempotencyRepository consumerIdempotencyRepository;

    @InjectMocks
    private IdempotencyCleanupJob idempotencyCleanupJob;

    @Test
    @DisplayName("Should delete expired idempotency records after default 7-day grace period")
    void cleanupExpiredIdempotencyRecords_DefaultGraceDays() {
        List<String> batch1 = List.of("id1", "id2");
        when(consumerIdempotencyRepository.findExpiredIdsBeforeRetentionDays(7, 500))
                .thenReturn(batch1)
                .thenReturn(Collections.emptyList());
        when(consumerIdempotencyRepository.deleteByIds(batch1)).thenReturn(2);

        idempotencyCleanupJob.cleanupExpiredIdempotencyRecords();

        verify(consumerIdempotencyRepository, times(2)).findExpiredIdsBeforeRetentionDays(7, 500);
        verify(consumerIdempotencyRepository).deleteByIds(batch1);
    }

    @Test
    @DisplayName("Should respect configured retention days after expiry")
    void cleanupExpiredIdempotencyRecords_CustomGraceDays() {
        ReflectionTestUtils.setField(idempotencyCleanupJob, "retentionDaysAfterExpiry", 14);
        when(consumerIdempotencyRepository.findExpiredIdsBeforeRetentionDays(14, 500))
                .thenReturn(Collections.emptyList());

        idempotencyCleanupJob.cleanupExpiredIdempotencyRecords();

        verify(consumerIdempotencyRepository).findExpiredIdsBeforeRetentionDays(14, 500);
        verify(consumerIdempotencyRepository, never()).deleteByIds(anyList());
    }
}
