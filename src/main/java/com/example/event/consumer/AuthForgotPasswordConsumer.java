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
public class AuthForgotPasswordConsumer {

    private final MailService mailService;
    private final RedisService redisService;
    private final KafkaConsumerSupport consumerSupport;

    private static final String LOG_PREFIX = "[AUTH-FORGOT-CONSUMER]";
    private static final String CONSUMER_GROUP = "AUTH_FORGOT_PASSWORD";
    private static final String FORGOT_OTP_PREFIX = "forgot:otp:";
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(1);
    private static final Duration COMPLETED_TTL = Duration.ofMinutes(15);

    @RetryableTopic(attempts = "3", backoff = @Backoff(delay = 5_000, multiplier = 3.0), numPartitions = "1", concurrency = "1", replicationFactor = "1", topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE, retryTopicSuffix = "-retry", dltTopicSuffix = "-dlt", exclude = {
            NonRetryableMessageException.class, IllegalArgumentException.class, NullPointerException.class })
    @KafkaListener(topics = KafkaTopicConfig.AUTH_FORGOT_PASSWORD_EMAIL_TOPIC, groupId = KafkaTopicConfig.AUTH_FORGOT_PASSWORD_EMAIL_GROUP, concurrency = "3")
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        Map<String, String> value = consumerSupport.parsePayloadMap(record);
        String email = value.get("email");
        String otp = value.get("otp");
        String resetToken = value.get("resetToken");
        String outboxId = consumerSupport.extractOutboxId(record, value);
        if (!StringUtils.hasText(email)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu email");
        }
        if (!StringUtils.hasText(otp)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu otp");
        }
        if (!StringUtils.hasText(resetToken)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu resetToken");
        }
        if (!StringUtils.hasText(outboxId)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu _outboxId");
        }

        log.info("{} Bắt đầu xử lý gửi email OTP topic={}, partition={}, offset={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset());

        consumerSupport.executeWithIdempotency(
                CONSUMER_GROUP,
                outboxId,
                LOCK_TIMEOUT,
                COMPLETED_TTL,
                record,
                ack,
                () -> sendOtpEmail(email, otp, resetToken));
    }

    private void sendOtpEmail(String email, String otp, String resetToken) {
        String latestOtp = redisService.get(FORGOT_OTP_PREFIX + resetToken, String.class);
        if (!otp.equals(latestOtp)) {
            log.info("{} Bỏ qua email OTP cũ/hết hạn cho email={} (resetToken={}).",
                    LOG_PREFIX, email, resetToken);
            return;
        }
        mailService.sendForgotPasswordOtp(email, otp, resetToken);
    }

    @DltHandler
    public void handleDlt(
            ConsumerRecord<String, String> record,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String exceptionMessage,
            Acknowledgment ack) {
        log.error("{} [DLT] Lỗi gửi email OTP quên mật khẩu: topic={}, partition={}, offset={}, key={}, error={}, payload={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), record.key(),
                exceptionMessage, record.value());
        if (ack != null) {
            ack.acknowledge();
        }
    }
}
