package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.ReservationStatus;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.DistributedLockService;
import com.example.event.service.ReservationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationTimeoutConsumer {

    private static final String LOG_PREFIX = "[RESERVATION-TIMEOUT-CONSUMER]";
    private static final String CONSUMER_GROUP = "RESERVATION_TIMEOUT";
    private static final String TIMEOUT_ACTOR = "timeout-consumer";
    private static final String RESERVATION_LOCK_KEY_FORMAT = "RESERVATION_LOCK:%s";
    private static final long RESERVATION_LOCK_WAIT_SECONDS = 2L;
    private static final long RESERVATION_LOCK_LEASE_SECONDS = 10L;
    private static final Duration COMPLETED_TTL = Duration.ofDays(7);

    private final KafkaConsumerSupport consumerSupport;
    private final ConsumerIdempotencyService consumerIdempotencyService;
    private final DistributedLockService distributedLockService;
    private final TransactionTemplate transactionTemplate;
    private final ReservationService reservationService;

    @RetryableTopic(
            attempts = "3",
            backoff = @Backoff(delay = 3_000, multiplier = 3.0),
            numPartitions = "1",
            concurrency = "1",
            replicationFactor = "1",
            topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE,
            retryTopicSuffix = "-retry",
            dltTopicSuffix = "-dlt",
            exclude = { NonRetryableMessageException.class, IllegalArgumentException.class, NullPointerException.class }
    )
    @KafkaListener(
            topics = KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC,
            groupId = KafkaTopicConfig.RESERVATION_TIMEOUT_GROUP,
            concurrency = "3"
    )
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        Map<String, String> payload = consumerSupport.parsePayloadMap(record);
        String reservationId = payload.get("reservationId");
        if (!StringUtils.hasText(reservationId)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu reservationId");
        }

        log.info("{} Bắt đầu giải phóng đơn hết hạn: topic={}, partition={}, offset={}, reservationId={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), reservationId);

        String lockKey = String.format(RESERVATION_LOCK_KEY_FORMAT, reservationId);
        distributedLockService.executeWithLock(
                lockKey,
                RESERVATION_LOCK_WAIT_SECONDS,
                RESERVATION_LOCK_LEASE_SECONDS,
                ErrorCode.RESERVATION_LOCK_FAILED,
                () -> transactionTemplate.executeWithoutResult(status -> releaseInTransaction(reservationId)));

        ack.acknowledge();
        log.info("{} Hoàn tất xử lý đơn hết hạn reservationId={}", LOG_PREFIX, reservationId);
    }

    private void releaseInTransaction(String reservationId) {
        if (!consumerIdempotencyService.tryMarkCompletedInTransaction(
                CONSUMER_GROUP, reservationId, COMPLETED_TTL)) {
            log.info("{} Đã xử lý trước đó, bỏ qua giải phóng reservationId={}.",
                    LOG_PREFIX, reservationId);
            return;
        }
        reservationService.releaseReservationResources(
                reservationId,
                LocalDateTime.now(),
                ReservationStatus.EXPIRED,
                TIMEOUT_ACTOR);
    }

    @DltHandler
    public void handleDlt(
            ConsumerRecord<String, String> record,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String exceptionMessage,
            Acknowledgment ack) {
        log.error("{} [DLT] Lỗi xử lý hết hạn reservation: topic={}, partition={}, offset={}, key={}, error={}, payload={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), record.key(),
                exceptionMessage, record.value());
        if (ack != null) {
            ack.acknowledge();
        }
    }
}
