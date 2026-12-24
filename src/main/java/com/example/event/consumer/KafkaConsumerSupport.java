package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.exception.RetryableInProgressException;
import com.example.event.service.ConsumerIdempotencyService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Helper dùng chung cho các Kafka consumer để tránh lặp logic parse JSON,
 * trích xuất _outboxId, thực thi idempotency, manual ACK và ghi log DLT.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KafkaConsumerSupport {

    private static final String DEFAULT_LOG_PREFIX = "[KAFKA-CONSUMER]";
    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };
    private static final List<Map.Entry<String, String>> TOPIC_LOG_PREFIXES = List.of(
            Map.entry(KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC, "[QDRANT-CONSUMER]"),
            Map.entry(KafkaTopicConfig.TICKET_EMAIL_TOPIC, "[TICKET-CONSUMER]"),
            Map.entry(KafkaTopicConfig.RESERVATION_INVENTORY_TOPIC, "[RESERVATION-CONSUMER]"),
            Map.entry(KafkaTopicConfig.AUTH_VERIFY_EMAIL_TOPIC, "[AUTH-CONSUMER]"),
            Map.entry(KafkaTopicConfig.AUTH_FORGOT_PASSWORD_EMAIL_TOPIC, "[AUTH-FORGOT-CONSUMER]"));

    private final ObjectMapper objectMapper;
    private final ConsumerIdempotencyService consumerIdempotencyService;

    /**
     * Parse JSON payload sang Map<String, String>. Nếu lỗi format sẽ ném
     * NonRetryableMessageException
     * để đẩy thẳng vào DLT mà không retry.
     */
    public Map<String, String> parsePayloadMap(ConsumerRecord<String, String> record) {
        return readJson(record, json -> objectMapper.readValue(json, STRING_MAP_TYPE));
    }

    /**
     * Parse JSON payload sang DTO cụ thể. Nếu lỗi format sẽ ném
     * NonRetryableMessageException
     * để đẩy thẳng vào DLT mà không retry.
     */
    public <T> T parsePayload(ConsumerRecord<String, String> record, Class<T> targetType) {
        return readJson(record, json -> objectMapper.readValue(json, targetType));
    }

    /**
     * Lấy outboxId ưu tiên từ Kafka header X-Outbox-Id, fallback về trường
     * "_outboxId" trong JSON.
     */
    public String extractOutboxId(ConsumerRecord<String, String> record, Map<String, String> payload) {
        String fromHeader = extractOutboxIdFromHeader(record);
        if (fromHeader != null) {
            return fromHeader;
        }
        return payload != null ? payload.get("_outboxId") : null;
    }

    public String extractOutboxId(ConsumerRecord<String, String> record) {
        String fromHeader = extractOutboxIdFromHeader(record);
        if (fromHeader != null) {
            return fromHeader;
        }
        if (record == null || record.value() == null || record.value().isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(record.value());
            String fromJson = node.path("_outboxId").asText(null);
            return (fromJson != null && !fromJson.isBlank()) ? fromJson : null;
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    /**
     * Thực thi tác vụ với idempotency và chỉ ACK khi EXECUTED hoặc
     * ALREADY_COMPLETED.
     * Nếu IN_PROGRESS thì ném RetryableInProgressException để chuyển sang retry
     * topic.
     */
    public void executeWithIdempotency(
            String consumerGroup,
            String outboxId,
            Duration lockTimeout,
            Duration retentionTtl,
            ConsumerRecord<String, String> record,
            Acknowledgment ack,
            Runnable action) {

        String logPrefix = resolveLogPrefix(record);
        IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                consumerGroup,
                outboxId,
                lockTimeout,
                retentionTtl,
                action);

        switch (result) {
            case EXECUTED -> {
                ack.acknowledge();
                log.info("{} Xử lý thành công topic={}, partition={}, offset={}, outboxId={}",
                        logPrefix, record.topic(), record.partition(), record.offset(), outboxId);
            }
            case ALREADY_COMPLETED -> {
                ack.acknowledge();
                log.info("{} Đã xử lý trước đó (outboxId={}), ACK topic={}, partition={}, offset={}",
                        logPrefix, outboxId, record.topic(), record.partition(), record.offset());
            }
            case IN_PROGRESS -> {
                log.warn("{} Đang có worker khác xử lý (outboxId={}), đẩy sang retry topic={}, partition={}, offset={}",
                        logPrefix, outboxId, record.topic(), record.partition(), record.offset());
                throw new RetryableInProgressException(
                        logPrefix + " Message đang IN_PROGRESS cho outboxId=" + outboxId);
            }
        }
    }

    private <T> T readJson(ConsumerRecord<String, String> record, ThrowingJsonReader<T> reader) {
        String logPrefix = resolveLogPrefix(record);
        if (record == null || record.value() == null || record.value().isBlank()) {
            throw new NonRetryableMessageException(logPrefix + " Payload rỗng");
        }
        try {
            return reader.read(record.value());
        } catch (JsonProcessingException e) {
            throw new NonRetryableMessageException(logPrefix + " Payload JSON không hợp lệ: " + e.getMessage(), e);
        }
    }

    private String extractOutboxIdFromHeader(ConsumerRecord<String, String> record) {
        if (record == null || record.headers() == null) {
            return null;
        }
        Header header = record.headers().lastHeader(KafkaTopicConfig.HEADER_OUTBOX_ID);
        if (header != null && header.value() != null) {
            String fromHeader = new String(header.value(), StandardCharsets.UTF_8);
            if (!fromHeader.isBlank()) {
                return fromHeader;
            }
        }
        return null;
    }

    private String resolveLogPrefix(ConsumerRecord<String, String> record) {
        if (record == null || record.topic() == null) {
            return DEFAULT_LOG_PREFIX;
        }
        String topic = record.topic();
        for (Map.Entry<String, String> entry : TOPIC_LOG_PREFIXES) {
            if (topic.startsWith(entry.getKey())) {
                return entry.getValue();
            }
        }
        return DEFAULT_LOG_PREFIX;
    }

    @FunctionalInterface
    private interface ThrowingJsonReader<T> {
        T read(String json) throws JsonProcessingException;
    }
}
