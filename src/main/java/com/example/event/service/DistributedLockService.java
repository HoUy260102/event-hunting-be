package com.example.event.service;

import com.example.event.constant.ErrorCode;

import java.util.function.Supplier;

public interface DistributedLockService {

    /**
     * Thực thi tác vụ bên trong Redisson distributed lock.
     * Nếu leaseTimeSeconds <= 0, Redisson sử dụng Watchdog tự động gia hạn cho tới khi unlock.
     */
    <T> T executeWithLock(
            String lockKey,
            long waitTimeSeconds,
            long leaseTimeSeconds,
            ErrorCode lockFailedErrorCode,
            Supplier<T> action
    );

    void executeWithLock(
            String lockKey,
            long waitTimeSeconds,
            long leaseTimeSeconds,
            ErrorCode lockFailedErrorCode,
            Runnable action
    );
}
