package com.example.event.service;

import com.example.event.constant.IdempotencyExecutionResult;

import java.time.Duration;

public interface ConsumerIdempotencyService {

    /**
     * Thực thi action theo cơ chế idempotent trên MySQL (không giữ transaction DB khi chạy action).
     *
     * @param consumerGroup  Nhóm consumer (VD: TICKET_EMAIL, AUTH_VERIFY_EMAIL)
     * @param idempotencyKey Key chống xử lý trùng (outboxId)
     * @param lockTimeout    Thời gian giữ khóa tối đa khi PROCESSING
     * @param retentionTtl   Thời gian lưu vết sau khi hoàn tất
     * @param action         Tác vụ nghiệp vụ cần thực thi tối đa 1 lần
     * @return Kết quả thực thi để consumer quyết định ACK hay giữ lại retry
     */
    IdempotencyExecutionResult executeIdempotently(
            String consumerGroup,
            String idempotencyKey,
            Duration lockTimeout,
            Duration retentionTtl,
            Runnable action
    );

    /**
     * Ghi nhận idempotency trạng thái COMPLETED trực tiếp trong transaction DB hiện tại.
     * Nếu key đã tồn tại thì trả về false để caller bỏ qua xử lý trùng.
     */
    boolean tryMarkCompletedInTransaction(
            String consumerGroup,
            String idempotencyKey,
            Duration retentionTtl
    );
}
