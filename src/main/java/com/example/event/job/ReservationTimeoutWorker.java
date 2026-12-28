package com.example.event.job;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.service.ReservationTimeoutScheduleService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationTimeoutWorker {

    private static final int BATCH_SIZE = 100;
    private static final long KAFKA_SEND_TIMEOUT_SECONDS = 5L;

    private final ReservationTimeoutScheduleService reservationTimeoutScheduleService;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    /**
     * Quét định kỳ mỗi 3s từ Redis Sorted Set các đơn đã đến hạn,
     * đẩy sang Kafka xử lý song song và xóa khỏi ZSET sau khi broker ACK.
     */
    @Scheduled(fixedDelay = 3000)
    @SchedulerLock(name = "reservationTimeoutWorker", lockAtMostFor = "PT30S", lockAtLeastFor = "PT0S")
    public void pollAndDispatch() {
        LocalDateTime now = LocalDateTime.now();
        List<String> expiredReservationIds = reservationTimeoutScheduleService
                .findExpiredReservationIds(now, BATCH_SIZE);

        if (expiredReservationIds.isEmpty()) {
            return;
        }

        log.info("[RESERVATION-TIMEOUT-WORKER] Phát hiện {} đơn hàng hết hạn trong ZSET",
                expiredReservationIds.size());

        for (String reservationId : expiredReservationIds) {
            try {
                String payloadJson = objectMapper.writeValueAsString(Map.of("reservationId", reservationId));
                ProducerRecord<String, String> record = new ProducerRecord<>(
                        KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC,
                        reservationId,
                        payloadJson);

                SendResult<String, String> sendResult = kafkaTemplate.send(record)
                        .get(KAFKA_SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                reservationTimeoutScheduleService.remove(reservationId);
                log.info("[RESERVATION-TIMEOUT-WORKER] Đã đẩy reservationId={} vào Kafka topic={} partition={} offset={}",
                        reservationId,
                        KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC,
                        sendResult.getRecordMetadata().partition(),
                        sendResult.getRecordMetadata().offset());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("[RESERVATION-TIMEOUT-WORKER] Worker bị gián đoạn khi gửi reservationId={}",
                        reservationId, e);
                break;
            } catch (Exception e) {
                log.error("[RESERVATION-TIMEOUT-WORKER] Lỗi đẩy reservationId={} sang Kafka, sẽ thử lại lượt sau: {}",
                        reservationId, e.getMessage(), e);
            }
        }
    }
}
