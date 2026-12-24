package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.MailService;
import com.example.event.service.RedisService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthForgotPasswordConsumerTest {

    @Mock
    private MailService mailService;

    @Mock
    private RedisService redisService;

    @Mock
    private ConsumerIdempotencyService consumerIdempotencyService;

    @Mock
    private Acknowledgment acknowledgment;

    private AuthForgotPasswordConsumer authForgotPasswordConsumer;

    @BeforeEach
    void setUp() {
        KafkaConsumerSupport consumerSupport = new KafkaConsumerSupport(new ObjectMapper(), consumerIdempotencyService);
        authForgotPasswordConsumer = new AuthForgotPasswordConsumer(mailService, redisService, consumerSupport);
    }

    @Test
    @DisplayName("Should send OTP email and ACK when OTP matches latest Redis value for resetToken")
    void onMessage_Executed_Ack() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_FORGOT_PASSWORD_EMAIL_TOPIC,
                0,
                1L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"otp\":\"654321\",\"resetToken\":\"rt-1\",\"_outboxId\":\"outbox-f1\"}");

        when(redisService.get("forgot:otp:rt-1", String.class)).thenReturn("654321");
        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_FORGOT_PASSWORD"), eq("outbox-f1"), eq(Duration.ofMinutes(1)), eq(Duration.ofMinutes(15)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        authForgotPasswordConsumer.onMessage(record, acknowledgment);

        verify(mailService).sendForgotPasswordOtp("a@example.com", "654321", "rt-1");
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should skip sending OTP and ACK when OTP is superseded or expired in Redis")
    void onMessage_StaleOtp_SkipsAndAcks() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_FORGOT_PASSWORD_EMAIL_TOPIC,
                0,
                1L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"otp\":\"111111\",\"resetToken\":\"rt-1\",\"_outboxId\":\"outbox-f-old\"}");

        when(redisService.get("forgot:otp:rt-1", String.class)).thenReturn("999999");
        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_FORGOT_PASSWORD"), eq("outbox-f-old"), eq(Duration.ofMinutes(1)), eq(Duration.ofMinutes(15)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        authForgotPasswordConsumer.onMessage(record, acknowledgment);

        verifyNoInteractions(mailService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should skip sending and ACK when ALREADY_COMPLETED")
    void onMessage_AlreadyCompleted_Ack() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_FORGOT_PASSWORD_EMAIL_TOPIC,
                0,
                2L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"otp\":\"654321\",\"resetToken\":\"rt-1\",\"_outboxId\":\"outbox-f2\"}");

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_FORGOT_PASSWORD"), eq("outbox-f2"), eq(Duration.ofMinutes(1)), eq(Duration.ofMinutes(15)), any()))
                .thenReturn(IdempotencyExecutionResult.ALREADY_COMPLETED);

        authForgotPasswordConsumer.onMessage(record, acknowledgment);

        verifyNoInteractions(mailService, redisService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should propagate exception and not ACK when execution fails")
    void onMessage_Failure_ThrowsAndNoAck() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_FORGOT_PASSWORD_EMAIL_TOPIC,
                0,
                3L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"otp\":\"654321\",\"resetToken\":\"rt-1\",\"_outboxId\":\"outbox-f3\"}");

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_FORGOT_PASSWORD"), eq("outbox-f3"), eq(Duration.ofMinutes(1)), eq(Duration.ofMinutes(15)), any()))
                .thenThrow(new RuntimeException("SMTP error"));

        assertThrows(RuntimeException.class,
                () -> authForgotPasswordConsumer.onMessage(record, acknowledgment));

        verifyNoInteractions(acknowledgment);
    }

    @Test
    @DisplayName("Should throw NonRetryableMessageException when resetToken is missing")
    void onMessage_MissingResetToken_ThrowsNonRetryable() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_FORGOT_PASSWORD_EMAIL_TOPIC,
                0,
                4L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"otp\":\"654321\",\"_outboxId\":\"outbox-f4\"}");

        assertThrows(NonRetryableMessageException.class,
                () -> authForgotPasswordConsumer.onMessage(record, acknowledgment));

        verifyNoInteractions(mailService, redisService, acknowledgment);
    }
}
