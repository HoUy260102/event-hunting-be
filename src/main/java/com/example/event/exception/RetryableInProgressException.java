package com.example.event.exception;

/**
 * Lỗi tạm thời khi idempotency key đang ở trạng thái IN_PROGRESS ở một worker khác.
 * Ném exception này để Kafka @RetryableTopic đưa message sang retry topic kiểm tra lại sau.
 */
public class RetryableInProgressException extends RuntimeException {

    public RetryableInProgressException(String message) {
        super(message);
    }
}
