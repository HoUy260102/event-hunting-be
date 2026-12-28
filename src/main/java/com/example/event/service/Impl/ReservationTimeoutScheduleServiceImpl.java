package com.example.event.service.Impl;

import com.example.event.service.ReservationTimeoutScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationTimeoutScheduleServiceImpl implements ReservationTimeoutScheduleService {

    public static final String RESERVATION_TIMEOUT_ZSET_KEY = "reservation:timeout:zset";

    private final RedisTemplate<String, String> redisTemplate;

    @Override
    public void schedule(String reservationId, LocalDateTime expiresAt) {
        if (!StringUtils.hasText(reservationId) || expiresAt == null) {
            return;
        }
        try {
            double score = toEpochMillis(expiresAt);
            redisTemplate.opsForZSet().add(RESERVATION_TIMEOUT_ZSET_KEY, reservationId, score);
            log.debug("[RESERVATION-TIMEOUT-ZSET] Đã đăng ký reservationId={}, expiresAt={}", reservationId, expiresAt);
        } catch (Exception e) {
            log.warn("[RESERVATION-TIMEOUT-ZSET] Lỗi khi ZADD reservationId={}: {}", reservationId, e.getMessage());
        }
    }

    @Override
    public void remove(String reservationId) {
        if (!StringUtils.hasText(reservationId)) {
            return;
        }
        try {
            redisTemplate.opsForZSet().remove(RESERVATION_TIMEOUT_ZSET_KEY, reservationId);
            log.debug("[RESERVATION-TIMEOUT-ZSET] Đã xóa reservationId={} khỏi ZSET", reservationId);
        } catch (Exception e) {
            log.warn("[RESERVATION-TIMEOUT-ZSET] Lỗi khi ZREM reservationId={}: {}", reservationId, e.getMessage());
        }
    }

    @Override
    public List<String> findExpiredReservationIds(LocalDateTime now, int batchSize) {
        if (now == null || batchSize <= 0) {
            return Collections.emptyList();
        }
        try {
            double maxScore = toEpochMillis(now);
            Set<String> expiredIds = redisTemplate.opsForZSet()
                    .rangeByScore(RESERVATION_TIMEOUT_ZSET_KEY, 0, maxScore, 0, batchSize);
            if (expiredIds == null || expiredIds.isEmpty()) {
                return Collections.emptyList();
            }
            return new ArrayList<>(expiredIds);
        } catch (Exception e) {
            log.error("[RESERVATION-TIMEOUT-ZSET] Lỗi khi poll các đơn hết hạn từ ZSET: {}", e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    private long toEpochMillis(LocalDateTime dateTime) {
        return dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
