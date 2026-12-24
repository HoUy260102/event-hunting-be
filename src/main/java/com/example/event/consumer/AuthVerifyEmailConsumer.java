package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.service.MailService;
import com.example.event.service.RedisService;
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
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class AuthVerifyEmailConsumer {

    private final MailService mailService;
    private final RedisService redisService;
    private final KafkaConsumerSupport consumerSupport;

    private static final String LOG_PREFIX = "[AUTH-CONSUMER]";
    private static final String CONSUMER_GROUP = "AUTH_VERIFY_EMAIL";
    private static final String VERIFY_TOKEN_PREFIX = "auth:";
    private static final String VERIFY_TOKEN_SUFFIX = ":verify-token";
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration COMPLETED_TTL = Duration.ofHours(24);

    @RetryableTopic(attempts = "3", backoff = @Backoff(delay = 15_000, multiplier = 3.0), numPartitions = "1", concurrency = "1", replicationFactor = "1", topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE, retryTopicSuffix = "-retry", dltTopicSuffix = "-dlt", exclude = {
            NonRetryableMessageException.class, IllegalArgumentException.class, NullPointerException.class })
    @KafkaListener(topics = KafkaTopicConfig.AUTH_VERIFY_EMAIL_TOPIC, groupId = KafkaTopicConfig.AUTH_VERIFY_EMAIL_GROUP, concurrency = "3")
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        Map<String, String> value = consumerSupport.parsePayloadMap(record);
        String email = value.get("email");
        String verifyToken = value.get("verifyToken");
        String outboxId = consumerSupport.extractOutboxId(record, value);
        if (!StringUtils.hasText(email)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu email");
        }
        if (!StringUtils.hasText(verifyToken)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu verifyToken");
        }
        if (!StringUtils.hasText(outboxId)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu _outboxId");
        }

        log.info("{} Bắt đầu xử lý gửi email xác thực topic={}, partition={}, offset={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset());

        consumerSupport.executeWithIdempotency(
                CONSUMER_GROUP,
                outboxId,
                LOCK_TIMEOUT,
                COMPLETED_TTL,
                record,
                ack,
                () -> sendVerifyEmail(email, verifyToken));
    }

    private void sendVerifyEmail(String email, String verifyToken) {
        String latestToken = redisService.get(VERIFY_TOKEN_PREFIX + email + VERIFY_TOKEN_SUFFIX, String.class);
        if (!verifyToken.equals(latestToken)) {
            log.info("{} Bỏ qua email xác thực cũ/đã hoàn tất cho email={}.", LOG_PREFIX, email);
            return;
        }
        mailService.registerUser(verifyToken, email);
    }

    @DltHandler
    public void handleDlt(
            ConsumerRecord<String, String> record,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String exceptionMessage,
            Acknowledgment ack) {
        log.error("{} [DLT] Lỗi gửi email xác thực: topic={}, partition={}, offset={}, key={}, error={}, payload={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), record.key(),
                exceptionMessage, record.value());
        if (ack != null) {
            ack.acknowledge();
        }
    }
}
