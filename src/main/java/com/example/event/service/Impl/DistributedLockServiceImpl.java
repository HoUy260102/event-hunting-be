package com.example.event.service.Impl;

import com.example.event.constant.ErrorCode;
import com.example.event.exception.AppException;
import com.example.event.service.DistributedLockService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Slf4j
@Service
@RequiredArgsConstructor
public class DistributedLockServiceImpl implements DistributedLockService {

    private final RedissonClient redissonClient;

    @Override
    public <T> T executeWithLock(
            String lockKey,
            long waitTimeSeconds,
            long leaseTimeSeconds,
            ErrorCode lockFailedErrorCode,
            Supplier<T> action) {
        RLock lock = redissonClient.getLock(lockKey);
        boolean acquired = false;
        try {
            acquired = leaseTimeSeconds <= 0
                    ? lock.tryLock(waitTimeSeconds, TimeUnit.SECONDS)
                    : lock.tryLock(waitTimeSeconds, leaseTimeSeconds, TimeUnit.SECONDS);

            if (!acquired) {
                log.warn("[REDISSON-LOCK] Không thể lấy lock cho key={}", lockKey);
                throw new AppException(lockFailedErrorCode);
            }

            return action.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[REDISSON-LOCK] Thread bị gián đoạn khi chờ lock key={}", lockKey, e);
            throw new AppException(lockFailedErrorCode);
        } finally {
            if (acquired && lock.isHeldByCurrentThread()) {
                try {
                    lock.unlock();
                } catch (Exception e) {
                    log.warn("[REDISSON-LOCK] Lỗi khi giải phóng lock key={}: {}", lockKey, e.getMessage());
                }
            }
        }
    }

    @Override
    public void executeWithLock(
            String lockKey,
            long waitTimeSeconds,
            long leaseTimeSeconds,
            ErrorCode lockFailedErrorCode,
            Runnable action) {
        executeWithLock(lockKey, waitTimeSeconds, leaseTimeSeconds, lockFailedErrorCode, () -> {
            action.run();
            return null;
        });
    }
}
