package com.example.event.service;

import java.time.LocalDateTime;
import java.util.List;

public interface ReservationTimeoutScheduleService {

    /**
     * Đăng ký thời điểm hết hạn của đơn đặt chỗ vào Redis Sorted Set.
     */
    void schedule(String reservationId, LocalDateTime expiresAt);

    /**
     * Xóa đơn đặt chỗ khỏi Redis Sorted Set khi đã xử lý hoặc kết thúc sớm.
     */
    void remove(String reservationId);

    /**
     * Lấy danh sách các reservationId đã hết hạn (score <= now) theo batch.
     */
    List<String> findExpiredReservationIds(LocalDateTime now, int batchSize);
}
