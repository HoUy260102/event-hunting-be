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
public class AuthVerifyEmailConsumer implements StreamListener<String, MapRecord<String, String, String>> {

    private final MailService mailService;
    private final StringRedisTemplate stringRedisTemplate;
    private final ConsumerIdempotencyService consumerIdempotencyService;

    private static final String CONSUMER_GROUP = "AUTH_VERIFY_EMAIL";
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration COMPLETED_TTL = Duration.ofHours(24);

    @Override
    public void onMessage(MapRecord<String, String, String> record) {
        String recordId = record.getId().getValue();
        log.info("[AUTH-CONSUMER] Bắt đầu xử lý gửi email xác thực record={}", recordId);

        try {
            String email = record.getValue().get("email");
            String verifyToken = record.getValue().get("verifyToken");
            String outboxId = record.getValue().get("_outboxId");

            if (email == null || verifyToken == null || outboxId == null
                    || email.isBlank() || verifyToken.isBlank() || outboxId.isBlank()) {
                log.warn("[AUTH-CONSUMER] Thiếu email, verifyToken hoặc _outboxId trong record {}, tiến hành ACK.",
                        recordId);
                ack(record);
                return;
            }

            IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                    CONSUMER_GROUP,
                    outboxId,
                    LOCK_TIMEOUT,
                    COMPLETED_TTL,
                    () -> mailService.registerUser(verifyToken, email));

            switch (result) {
                case EXECUTED -> {
                    ack(record);
                    log.info("[AUTH-CONSUMER] Gửi email xác thực thành công record={}, outboxId={} cho email={}",
                            recordId, outboxId, email);
                }
                case ALREADY_COMPLETED -> {
                    log.info("[AUTH-CONSUMER] Email xác thực cho token={} (outboxId={}) đã được gửi thành công trước đó. Bỏ qua và ACK record={}",
                            verifyToken, outboxId, recordId);
                    ack(record);
                }
                case IN_PROGRESS -> log.warn(
                        "[AUTH-CONSUMER] Email xác thực cho token={} (outboxId={}) đang được worker khác xử lý. Bỏ qua record={}",
                        verifyToken, outboxId, recordId);
            }

        } catch (Exception e) {
            log.error("[AUTH-CONSUMER] Gửi email xác thực thất bại record={}: {}", recordId, e.getMessage(), e);
        }
    }

    private void ack(MapRecord<String, String, String> record) {
        stringRedisTemplate.opsForStream().acknowledge(
                RedisStreamConfig.AUTH_STREAM_KEY,
                RedisStreamConfig.AUTH_GROUP_NAME,
                record.getId());
    }
}
