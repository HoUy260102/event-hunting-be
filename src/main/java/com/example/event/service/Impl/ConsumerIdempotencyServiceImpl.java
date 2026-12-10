package com.example.event.service.Impl;

import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.constant.IdempotencyStatus;
import com.example.event.entity.ConsumerIdempotency;
import com.example.event.repository.ConsumerIdempotencyRepository;
import com.example.event.service.ConsumerIdempotencyService;
import com.github.f4b6a3.ulid.UlidCreator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConsumerIdempotencyServiceImpl implements ConsumerIdempotencyService {

    private static final int MAX_ACQUIRE_ATTEMPTS = 2;

    private final ConsumerIdempotencyRepository consumerIdempotencyRepository;

    @Override
    public IdempotencyExecutionResult executeIdempotently(
            String consumerGroup,
            String idempotencyKey,
            Duration lockTimeout,
            Duration retentionTtl,
            Runnable action) {

        validateInputs(consumerGroup, idempotencyKey, lockTimeout, retentionTtl, action);

        long lockSeconds = Math.max(1L, lockTimeout.toSeconds());
        long ttlSeconds = Math.max(1L, retentionTtl.toSeconds());

        AcquireResult acquire = tryAcquire(consumerGroup, idempotencyKey, lockSeconds, ttlSeconds);
        if (acquire.status() == AcquireStatus.ALREADY_COMPLETED) {
            return IdempotencyExecutionResult.ALREADY_COMPLETED;
        }
        if (acquire.status() == AcquireStatus.IN_PROGRESS) {
            return IdempotencyExecutionResult.IN_PROGRESS;
        }

        // Thực thi tác vụ ngoài transaction DB để không giữ connection trong lúc tạo PDF / gửi SMTP
        try {
            action.run();
        } catch (Exception ex) {
            releaseLockSafely(consumerGroup, idempotencyKey, acquire.lockToken());
            throw ex;
        }

        int marked = consumerIdempotencyRepository.markCompleted(
                consumerGroup, idempotencyKey, acquire.lockToken(), ttlSeconds);
        if (marked == 0) {
            log.warn("[IDEMPOTENCY] Không thể cập nhật COMPLETED cho group={}, key={} (lockToken={} có thể đã hết hạn và bị worker khác takeover)",
                    consumerGroup, idempotencyKey, acquire.lockToken());
        }

        return IdempotencyExecutionResult.EXECUTED;
    }

    private AcquireResult tryAcquire(
            String consumerGroup,
            String idempotencyKey,
            long lockSeconds,
            long ttlSeconds) {

        String lockToken = UUID.randomUUID().toString();

        for (int attempt = 0; attempt < MAX_ACQUIRE_ATTEMPTS; attempt++) {
            String id = UlidCreator.getUlid().toString();

            int inserted = consumerIdempotencyRepository.insertIgnoreProcessing(
                    id, consumerGroup, idempotencyKey, lockToken, lockSeconds, ttlSeconds);
            if (inserted > 0) {
                return AcquireResult.acquired(lockToken);
            }

            int takenOver = consumerIdempotencyRepository.takeoverStaleLock(
                    consumerGroup, idempotencyKey, lockToken, lockSeconds, ttlSeconds);
            if (takenOver > 0) {
                return AcquireResult.acquired(lockToken);
            }

            Optional<ConsumerIdempotency> existing = consumerIdempotencyRepository
                    .findByConsumerGroupAndIdempotencyKey(consumerGroup, idempotencyKey);
            if (existing.isPresent()) {
                return existing.get().getStatus() == IdempotencyStatus.COMPLETED
                        ? AcquireResult.alreadyCompleted()
                        : AcquireResult.inProgress();
            }
            // Row vừa bị xóa bởi releaseLock hoặc cleanup job ngay giữa 2 lệnh -> thử chèn lại 1 lần
        }

        return AcquireResult.inProgress();
    }

    private void releaseLockSafely(String consumerGroup, String idempotencyKey, String lockToken) {
        try {
            consumerIdempotencyRepository.releaseLock(consumerGroup, idempotencyKey, lockToken);
        } catch (Exception ex) {
            log.error("[IDEMPOTENCY] Lỗi giải phóng lock cho group={}, key={}, lockToken={}: {}",
                    consumerGroup, idempotencyKey, lockToken, ex.getMessage(), ex);
        }
    }

    private void validateInputs(
            String consumerGroup,
            String idempotencyKey,
            Duration lockTimeout,
            Duration retentionTtl,
            Runnable action) {
        if (consumerGroup == null || consumerGroup.isBlank()) {
            throw new IllegalArgumentException("consumerGroup must not be blank");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey must not be blank");
        }
        if (lockTimeout == null || lockTimeout.isZero() || lockTimeout.isNegative()) {
            throw new IllegalArgumentException("lockTimeout must be positive");
        }
        if (retentionTtl == null || retentionTtl.isZero() || retentionTtl.isNegative()) {
            throw new IllegalArgumentException("retentionTtl must be positive");
        }
        if (action == null) {
            throw new IllegalArgumentException("action must not be null");
        }
    }

    private enum AcquireStatus {
        ACQUIRED,
        ALREADY_COMPLETED,
        IN_PROGRESS
    }

    private record AcquireResult(AcquireStatus status, String lockToken) {
        private static AcquireResult acquired(String lockToken) {
            return new AcquireResult(AcquireStatus.ACQUIRED, lockToken);
        }

        private static AcquireResult alreadyCompleted() {
            return new AcquireResult(AcquireStatus.ALREADY_COMPLETED, null);
        }

        private static AcquireResult inProgress() {
            return new AcquireResult(AcquireStatus.IN_PROGRESS, null);
        }
    }
}
