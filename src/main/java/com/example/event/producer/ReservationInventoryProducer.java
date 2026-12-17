package com.example.event.producer;

import com.example.event.config.RedisStreamConfig;
import com.example.event.service.OutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationInventoryProducer {

    private final OutboxService outboxService;

    public void sendConfirmInventory(String reservationId, String showId) {
        try {
            Map<String, String> fields = new HashMap<>();
            fields.put("reservationId", reservationId);
            fields.put("showId", showId);

            outboxService.publish(
                    "RESERVATION",
                    reservationId,
                    "RESERVATION_INVENTORY_DEDUCT",
                    RedisStreamConfig.RESERVATION_INVENTORY_STREAM_KEY,
                    fields);

            log.info("[RESERVATION-PRODUCER] Queued trừ tồn kho qua Outbox (reservationId={}, showId={})",
                    reservationId, showId);
        } catch (Exception e) {
            log.error("[RESERVATION-PRODUCER] Lỗi lưu sự kiện trừ tồn kho vào Outbox cho reservationId={}: {}",
                    reservationId, e.getMessage(), e);
            throw new RuntimeException("Lỗi lưu sự kiện trừ tồn kho vào Outbox", e);
        }
    }
}
