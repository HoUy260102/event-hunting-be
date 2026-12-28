package com.example.event.service;

import com.example.event.service.Impl.ReservationTimeoutScheduleServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReservationTimeoutScheduleServiceImplTest {

    @Mock
    private RedisTemplate<String, String> redisTemplate;

    @Mock
    private ZSetOperations<String, String> zSetOperations;

    @InjectMocks
    private ReservationTimeoutScheduleServiceImpl scheduleService;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
    }

    @Test
    @DisplayName("Should ZADD reservationId with epoch millis score when scheduling")
    void schedule_ValidInput_AddsToZSet() {
        LocalDateTime expiresAt = LocalDateTime.of(2026, 12, 26, 12, 30, 0);
        double expectedScore = expiresAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

        scheduleService.schedule("res-1", expiresAt);

        verify(zSetOperations).add(
                ReservationTimeoutScheduleServiceImpl.RESERVATION_TIMEOUT_ZSET_KEY,
                "res-1",
                expectedScore);
    }

    @Test
    @DisplayName("Should ignore Redis exception when scheduling so reservation creation is not broken")
    void schedule_RedisFailure_DoesNotThrow() {
        when(zSetOperations.add(anyString(), anyString(), anyDouble()))
                .thenThrow(new RuntimeException("Redis down"));

        assertDoesNotThrow(() -> scheduleService.schedule("res-1", LocalDateTime.now().plusMinutes(10)));
    }

    @Test
    @DisplayName("Should ZREM reservationId from ZSET when removing")
    void remove_ValidId_RemovesFromZSet() {
        scheduleService.remove("res-1");

        verify(zSetOperations).remove(
                ReservationTimeoutScheduleServiceImpl.RESERVATION_TIMEOUT_ZSET_KEY,
                "res-1");
    }

    @Test
    @DisplayName("Should poll expired reservation IDs up to batchSize")
    void findExpiredReservationIds_ReturnsOrderedIds() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 26, 12, 30, 0);
        double maxScore = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        Set<String> mockedSet = new LinkedHashSet<>(List.of("res-1", "res-2"));

        when(zSetOperations.rangeByScore(
                ReservationTimeoutScheduleServiceImpl.RESERVATION_TIMEOUT_ZSET_KEY,
                0,
                maxScore,
                0,
                100))
                .thenReturn(mockedSet);

        List<String> result = scheduleService.findExpiredReservationIds(now, 100);

        assertEquals(List.of("res-1", "res-2"), result);
    }

    @Test
    @DisplayName("Should return empty list when Redis poll fails")
    void findExpiredReservationIds_RedisFailure_ReturnsEmpty() {
        when(zSetOperations.rangeByScore(anyString(), anyDouble(), anyDouble(), anyLong(), anyLong()))
                .thenThrow(new RuntimeException("Redis timeout"));

        List<String> result = scheduleService.findExpiredReservationIds(LocalDateTime.now(), 100);

        assertTrue(result.isEmpty());
    }
}
