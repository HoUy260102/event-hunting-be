package com.example.event.exception;

/**
 * Lỗi vĩnh viễn khi xử lý message Kafka (sai định dạng JSON, thiếu trường bắt buộc...).
 * Được cấu hình exclude khỏi @RetryableTopic để chuyển thẳng vào Dead Letter Topic (DLT).
 */
public class NonRetryableMessageException extends RuntimeException {

    public NonRetryableMessageException(String message) {
        super(message);
    }

    public NonRetryableMessageException(String message, Throwable cause) {
        super(message, cause);
    }
}
