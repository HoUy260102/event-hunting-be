package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.EventStatus;
import com.example.event.dto.EventSyncDTO;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.repository.EventRepository;
import com.example.event.service.DistributedLockService;
import com.example.event.service.QdrantClientService;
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
import org.springframework.util.StringUtils;

import java.time.Duration;

@Slf4j
@Component
@RequiredArgsConstructor
public class EventQdrantConsumer {

    private final QdrantClientService qdrantClientService;
    private final EventRepository eventRepository;
    private final DistributedLockService distributedLockService;
    private final KafkaConsumerSupport consumerSupport;

    private static final String LOG_PREFIX = "[QDRANT-CONSUMER]";
    private static final String CONSUMER_GROUP = "EVENT_QDRANT_SYNC";
    private static final String QDRANT_SYNC_LOCK_KEY_FORMAT = "QDRANT_SYNC_LOCK:%s";
    private static final long QDRANT_LOCK_WAIT_SECONDS = 5L;
    private static final long QDRANT_LOCK_LEASE_SECONDS = 30L;
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration COMPLETED_TTL = Duration.ofDays(1);

    @RetryableTopic(attempts = "3", backoff = @Backoff(delay = 10_000, multiplier = 3.0), numPartitions = "1", concurrency = "1", replicationFactor = "1", topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE, retryTopicSuffix = "-retry", dltTopicSuffix = "-dlt", exclude = {
            NonRetryableMessageException.class, IllegalArgumentException.class, NullPointerException.class })
    @KafkaListener(topics = KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC, groupId = KafkaTopicConfig.EVENT_SEARCH_SYNC_GROUP, concurrency = "3")
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        EventSyncDTO eventSyncDTO = consumerSupport.parsePayload(record, EventSyncDTO.class);
        String eventId = eventSyncDTO.getEventId();
        String outboxId = consumerSupport.extractOutboxId(record);
        if (!StringUtils.hasText(eventId)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu eventId");
        }
        if (!StringUtils.hasText(outboxId)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu _outboxId");
        }

        String action = eventSyncDTO.getAction() != null ? eventSyncDTO.getAction() : "UPSERT";
        log.info("{} Bắt đầu xử lý topic={}, partition={}, offset={}, eventId={}, action={}, msgVersion={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(),
                eventId, action, eventSyncDTO.getVersion());

        consumerSupport.executeWithIdempotency(
                CONSUMER_GROUP,
                outboxId,
                LOCK_TIMEOUT,
                COMPLETED_TTL,
                record,
                ack,
                () -> syncEventWithLock(eventId, action, eventSyncDTO));
    }

    private void syncEventWithLock(String eventId, String action, EventSyncDTO eventSyncDTO) {
        String lockKey = String.format(QDRANT_SYNC_LOCK_KEY_FORMAT, eventId);
        distributedLockService.executeWithLock(
                lockKey,
                QDRANT_LOCK_WAIT_SECONDS,
                QDRANT_LOCK_LEASE_SECONDS,
                ErrorCode.QDRANT_SYNC_LOCK_FAILED,
                () -> syncEvent(eventId, action, eventSyncDTO));
    }

    private void syncEvent(String eventId, String action, EventSyncDTO eventSyncDTO) {
        Long msgVersion = eventSyncDTO.getVersion();
        Long dbVersion = eventRepository.findVersionById(eventId);

        if (dbVersion == null) {
            log.info("{} Event {} không tồn tại trong DB. Xóa khỏi Qdrant.", LOG_PREFIX, eventId);
            qdrantClientService.deleteEvent(eventId);
            return;
        }

        if (msgVersion != null && msgVersion < dbVersion) {
            log.info("{} Bỏ qua message cũ cho eventId={} (msgVersion={}, dbVersion={}).",
                    LOG_PREFIX, eventId, msgVersion, dbVersion);
            return;
        }

        if ("DELETE".equalsIgnoreCase(action)
                || eventSyncDTO.isDeleted()
                || eventSyncDTO.getStatus() != EventStatus.PUBLISHED) {
            log.info("{} Xóa eventId={} khỏi Qdrant (action={}, status={}, msgVersion={}, dbVersion={}).",
                    LOG_PREFIX, eventId, action, eventSyncDTO.getStatus(), msgVersion, dbVersion);
            qdrantClientService.deleteEvent(eventId);
            return;
        }

        qdrantClientService.upsertEvent(eventSyncDTO);
    }

    @DltHandler
    public void handleDlt(
            ConsumerRecord<String, String> record,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String exceptionMessage,
            Acknowledgment ack) {
        log.error("{} [DLT] Lỗi đồng bộ sự kiện Qdrant: topic={}, partition={}, offset={}, key={}, error={}, payload={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), record.key(),
                exceptionMessage, record.value());
        if (ack != null) {
            ack.acknowledge();
        }
    }
}
