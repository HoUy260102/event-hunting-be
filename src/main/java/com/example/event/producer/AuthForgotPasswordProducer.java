package com.example.event.producer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.service.OutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class AuthForgotPasswordProducer {

    private final OutboxService outboxService;

    public void sendForgotPasswordOtpEmail(String email, String otp, String resetToken) {
        try {
            Map<String, String> fields = Map.of(
                    "email", email,
                    "otp", otp,
                    "resetToken", resetToken,
                    "type", "AUTH_FORGOT_PASSWORD_OTP"
            );

            outboxService.publish("USER", email, "AUTH_FORGOT_PASSWORD_OTP",
                    KafkaTopicConfig.AUTH_FORGOT_PASSWORD_EMAIL_TOPIC, fields);
            log.info("[AUTH-FORGOT-PRODUCER] Queued OTP email qua Outbox (email={})", email);
        } catch (Exception e) {
            log.error("[AUTH-FORGOT-PRODUCER] Lỗi lưu OTP email vào Outbox: {}", e.getMessage(), e);
            throw new RuntimeException("Lỗi lưu sự kiện gửi mail OTP vào Outbox", e);
        }
    }
}
