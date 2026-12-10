package com.example.event.component;

import com.example.event.config.RedisStreamConfig;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.MailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.stream.StreamListener;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Slf4j
@Component
@RequiredArgsConstructor
public class AuthForgotPasswordConsumer implements StreamListener<String, MapRecord<String, String, String>> {

    private final MailService mailService;
    private final StringRedisTemplate stringRedisTemplate;
    private final ConsumerIdempotencyService consumerIdempotencyService;

    private static final String CONSUMER_GROUP = "AUTH_FORGOT_PASSWORD";
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(1);
    private static final Duration COMPLETED_TTL = Duration.ofMinutes(15);

    @Override
    public void onMessage(MapRecord<String, String, String> record) {
        String recordId = record.getId().getValue();
        log.info("[AUTH-FORGOT-CONSUMER] Bắt đầu xử lý gửi email OTP record={}", recordId);

        try {
            String email = record.getValue().get("email");
            String otp = record.getValue().get("otp");
            String outboxId = record.getValue().get("_outboxId");

            if (email == null || otp == null || outboxId == null
                    || email.isBlank() || otp.isBlank() || outboxId.isBlank()) {
                log.warn("[AUTH-FORGOT-CONSUMER] Thiếu trường dữ liệu hoặc _outboxId trong record {}, tiến hành ACK.", recordId);
                ack(record);
                return;
            }

            IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                    CONSUMER_GROUP,
                    outboxId,
                    LOCK_TIMEOUT,
                    COMPLETED_TTL,
                    () -> mailService.sendForgotPasswordOtp(email, otp)
            );

            switch (result) {
                case EXECUTED -> {
                    ack(record);
                    log.info("[AUTH-FORGOT-CONSUMER] Gửi OTP thành công record={}, outboxId={} cho email={}",
                            recordId, outboxId, email);
                }
                case ALREADY_COMPLETED -> {
                    log.info("[AUTH-FORGOT-CONSUMER] Email OTP cho email={} (outboxId={}) đã được gửi thành công trước đó. Bỏ qua và ACK record={}",
                            email, outboxId, recordId);
                    ack(record);
                }
                case IN_PROGRESS -> log.warn(
                        "[AUTH-FORGOT-CONSUMER] Email OTP cho email={} (outboxId={}) đang được worker khác xử lý. Bỏ qua record={}",
                        email, outboxId, recordId);
            }

        } catch (Exception e) {
            log.error("[AUTH-FORGOT-CONSUMER] Gửi OTP thất bại record={}: {}", recordId, e.getMessage(), e);
        }
    }

    private void ack(MapRecord<String, String, String> record) {
        stringRedisTemplate.opsForStream().acknowledge(
                RedisStreamConfig.FORGOT_PASSWORD_STREAM_KEY,
                RedisStreamConfig.FORGOT_PASSWORD_GROUP_NAME,
                record.getId());
    }
}
