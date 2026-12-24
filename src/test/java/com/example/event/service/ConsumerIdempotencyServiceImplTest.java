package com.example.event.service;

import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.constant.IdempotencyStatus;
import com.example.event.entity.ConsumerIdempotency;
import com.example.event.repository.ConsumerIdempotencyRepository;
import com.example.event.service.Impl.ConsumerIdempotencyServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConsumerIdempotencyServiceImplTest {

    @Mock
    private ConsumerIdempotencyRepository consumerIdempotencyRepository;

    @InjectMocks
    private ConsumerIdempotencyServiceImpl consumerIdempotencyService;

    private static final String GROUP = "TICKET_EMAIL";
    private static final String KEY = "res-123";
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration TTL = Duration.ofDays(7);

    @Test
    @DisplayName("Should acquire new lock, run action, and mark COMPLETED")
    void executeIdempotently_NewRecord_Success() {
        when(consumerIdempotencyRepository.insertIgnoreProcessing(
                anyString(), eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(1);
        when(consumerIdempotencyRepository.markCompleted(
                eq(GROUP), eq(KEY), anyString(), eq(604800L)))
                .thenReturn(1);

        AtomicBoolean ran = new AtomicBoolean(false);
        IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                GROUP, KEY, LOCK_TIMEOUT, TTL, () -> ran.set(true));

        assertEquals(IdempotencyExecutionResult.EXECUTED, result);
        assertTrue(ran.get());

        ArgumentCaptor<String> insertTokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(consumerIdempotencyRepository).insertIgnoreProcessing(
                anyString(), eq(GROUP), eq(KEY), insertTokenCaptor.capture(), eq(120L), eq(604800L));
        verify(consumerIdempotencyRepository).markCompleted(
                eq(GROUP), eq(KEY), eq(insertTokenCaptor.getValue()), eq(604800L));
        verify(consumerIdempotencyRepository, never()).releaseLock(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Should takeover stale/expired lock, run action, and mark COMPLETED")
    void executeIdempotently_Takeover_Success() {
        when(consumerIdempotencyRepository.insertIgnoreProcessing(
                anyString(), eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(0);
        when(consumerIdempotencyRepository.takeoverStaleLock(
                eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(1);
        when(consumerIdempotencyRepository.markCompleted(
                eq(GROUP), eq(KEY), anyString(), eq(604800L)))
                .thenReturn(1);

        AtomicBoolean ran = new AtomicBoolean(false);
        IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                GROUP, KEY, LOCK_TIMEOUT, TTL, () -> ran.set(true));

        assertEquals(IdempotencyExecutionResult.EXECUTED, result);
        assertTrue(ran.get());
        verify(consumerIdempotencyRepository).markCompleted(eq(GROUP), eq(KEY), anyString(), eq(604800L));
    }

    @Test
    @DisplayName("Should return ALREADY_COMPLETED and skip action when status is COMPLETED")
    void executeIdempotently_AlreadyCompleted() {
        when(consumerIdempotencyRepository.insertIgnoreProcessing(
                anyString(), eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(0);
        when(consumerIdempotencyRepository.takeoverStaleLock(
                eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(0);
        when(consumerIdempotencyRepository.findByConsumerGroupAndIdempotencyKey(GROUP, KEY))
                .thenReturn(Optional.of(ConsumerIdempotency.builder()
                        .status(IdempotencyStatus.COMPLETED)
                        .build()));

        AtomicBoolean ran = new AtomicBoolean(false);
        IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                GROUP, KEY, LOCK_TIMEOUT, TTL, () -> ran.set(true));

        assertEquals(IdempotencyExecutionResult.ALREADY_COMPLETED, result);
        assertFalse(ran.get());
        verify(consumerIdempotencyRepository, never()).markCompleted(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("Should return IN_PROGRESS and skip action when another worker holds active lock")
    void executeIdempotently_InProgress() {
        when(consumerIdempotencyRepository.insertIgnoreProcessing(
                anyString(), eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(0);
        when(consumerIdempotencyRepository.takeoverStaleLock(
                eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(0);
        when(consumerIdempotencyRepository.findByConsumerGroupAndIdempotencyKey(GROUP, KEY))
                .thenReturn(Optional.of(ConsumerIdempotency.builder()
                        .status(IdempotencyStatus.PROCESSING)
                        .build()));

        AtomicBoolean ran = new AtomicBoolean(false);
        IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                GROUP, KEY, LOCK_TIMEOUT, TTL, () -> ran.set(true));

        assertEquals(IdempotencyExecutionResult.IN_PROGRESS, result);
        assertFalse(ran.get());
        verify(consumerIdempotencyRepository, never()).markCompleted(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("Should retry insert when row disappears between takeover and lookup")
    void executeIdempotently_RowVanishedThenRetryAcquire() {
        when(consumerIdempotencyRepository.insertIgnoreProcessing(
                anyString(), eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(0)
                .thenReturn(1);
        when(consumerIdempotencyRepository.takeoverStaleLock(
                eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(0);
        when(consumerIdempotencyRepository.findByConsumerGroupAndIdempotencyKey(GROUP, KEY))
                .thenReturn(Optional.empty());
        when(consumerIdempotencyRepository.markCompleted(
                eq(GROUP), eq(KEY), anyString(), eq(604800L)))
                .thenReturn(1);

        AtomicBoolean ran = new AtomicBoolean(false);
        IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                GROUP, KEY, LOCK_TIMEOUT, TTL, () -> ran.set(true));

        assertEquals(IdempotencyExecutionResult.EXECUTED, result);
        assertTrue(ran.get());
        verify(consumerIdempotencyRepository, times(2)).insertIgnoreProcessing(
                anyString(), eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L));
    }

    @Test
    @DisplayName("Should release lock with matching lockToken and rethrow when action fails")
    void executeIdempotently_ActionThrows_ReleasesLock() {
        when(consumerIdempotencyRepository.insertIgnoreProcessing(
                anyString(), eq(GROUP), eq(KEY), anyString(), eq(120L), eq(604800L)))
                .thenReturn(1);

        RuntimeException boom = new RuntimeException("SMTP timeout");
        RuntimeException thrown = assertThrows(RuntimeException.class, () ->
                consumerIdempotencyService.executeIdempotently(GROUP, KEY, LOCK_TIMEOUT, TTL, () -> {
                    throw boom;
                }));

        assertSame(boom, thrown);

        ArgumentCaptor<String> insertTokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(consumerIdempotencyRepository).insertIgnoreProcessing(
                anyString(), eq(GROUP), eq(KEY), insertTokenCaptor.capture(), eq(120L), eq(604800L));
        verify(consumerIdempotencyRepository).releaseLock(
                eq(GROUP), eq(KEY), eq(insertTokenCaptor.getValue()));
        verify(consumerIdempotencyRepository, never()).markCompleted(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("tryMarkCompletedInTransaction should return true when insertIgnoreCompleted inserts 1 row")
    void tryMarkCompletedInTransaction_Inserted_ReturnsTrue() {
        when(consumerIdempotencyRepository.insertIgnoreCompleted(
                anyString(), eq(GROUP), eq(KEY), eq(604800L)))
                .thenReturn(1);

        boolean marked = consumerIdempotencyService.tryMarkCompletedInTransaction(GROUP, KEY, TTL);

        assertTrue(marked);
        verify(consumerIdempotencyRepository).insertIgnoreCompleted(
                anyString(), eq(GROUP), eq(KEY), eq(604800L));
    }

    @Test
    @DisplayName("tryMarkCompletedInTransaction should return false when insertIgnoreCompleted ignores duplicate")
    void tryMarkCompletedInTransaction_Duplicate_ReturnsFalse() {
        when(consumerIdempotencyRepository.insertIgnoreCompleted(
                anyString(), eq(GROUP), eq(KEY), eq(604800L)))
                .thenReturn(0);

        boolean marked = consumerIdempotencyService.tryMarkCompletedInTransaction(GROUP, KEY, TTL);

        assertFalse(marked);
    }
}
