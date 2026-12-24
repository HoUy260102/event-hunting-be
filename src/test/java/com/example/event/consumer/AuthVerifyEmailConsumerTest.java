package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.exception.RetryableInProgressException;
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
class AuthVerifyEmailConsumerTest {

    @Mock
    private MailService mailService;

    @Mock
    private RedisService redisService;

    @Mock
    private ConsumerIdempotencyService consumerIdempotencyService;

    @Mock
    private Acknowledgment acknowledgment;

    private AuthVerifyEmailConsumer authVerifyEmailConsumer;

    @BeforeEach
    void setUp() {
        KafkaConsumerSupport consumerSupport = new KafkaConsumerSupport(new ObjectMapper(), consumerIdempotencyService);
        authVerifyEmailConsumer = new AuthVerifyEmailConsumer(mailService, redisService, consumerSupport);
    }

    @Test
    @DisplayName("Should send verify email and ACK when token matches latest Redis token")
    void onMessage_Executed_Ack() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_VERIFY_EMAIL_TOPIC,
                0,
                1L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"verifyToken\":\"tok-123\",\"_outboxId\":\"outbox-v1\"}");

        when(redisService.get("auth:a@example.com:verify-token", String.class)).thenReturn("tok-123");
        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_VERIFY_EMAIL"), eq("outbox-v1"), eq(Duration.ofMinutes(2)), eq(Duration.ofHours(24)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        authVerifyEmailConsumer.onMessage(record, acknowledgment);

        verify(mailService).registerUser("tok-123", "a@example.com");
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should skip sending and ACK when verify token is superseded in Redis")
    void onMessage_StaleToken_SkipsMailAndAcks() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_VERIFY_EMAIL_TOPIC,
                0,
                1L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"verifyToken\":\"tok-old\",\"_outboxId\":\"outbox-v-old\"}");

        when(redisService.get("auth:a@example.com:verify-token", String.class)).thenReturn("tok-new");
        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_VERIFY_EMAIL"), eq("outbox-v-old"), eq(Duration.ofMinutes(2)), eq(Duration.ofHours(24)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        authVerifyEmailConsumer.onMessage(record, acknowledgment);

        verifyNoInteractions(mailService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should skip sending and ACK when ALREADY_COMPLETED")
    void onMessage_AlreadyCompleted_Ack() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_VERIFY_EMAIL_TOPIC,
                0,
                2L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"verifyToken\":\"tok-123\",\"_outboxId\":\"outbox-v2\"}");

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_VERIFY_EMAIL"), eq("outbox-v2"), eq(Duration.ofMinutes(2)), eq(Duration.ofHours(24)), any()))
                .thenReturn(IdempotencyExecutionResult.ALREADY_COMPLETED);

        authVerifyEmailConsumer.onMessage(record, acknowledgment);

        verifyNoInteractions(mailService, redisService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should throw RetryableInProgressException and not ACK when IN_PROGRESS")
    void onMessage_InProgress_ThrowsRetryable() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_VERIFY_EMAIL_TOPIC,
                0,
                3L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"verifyToken\":\"tok-123\",\"_outboxId\":\"outbox-v3\"}");

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_VERIFY_EMAIL"), eq("outbox-v3"), eq(Duration.ofMinutes(2)), eq(Duration.ofHours(24)), any()))
                .thenReturn(IdempotencyExecutionResult.IN_PROGRESS);

        assertThrows(RetryableInProgressException.class,
                () -> authVerifyEmailConsumer.onMessage(record, acknowledgment));

        verifyNoInteractions(mailService, redisService, acknowledgment);
    }

    @Test
    @DisplayName("Should throw NonRetryableMessageException when required fields are missing")
    void onMessage_MissingFields_ThrowsNonRetryable() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.AUTH_VERIFY_EMAIL_TOPIC,
                0,
                4L,
                "a@example.com",
                "{\"email\":\"a@example.com\",\"_outboxId\":\"outbox-v4\"}");

        assertThrows(NonRetryableMessageException.class,
                () -> authVerifyEmailConsumer.onMessage(record, acknowledgment));

        verifyNoInteractions(mailService, redisService, acknowledgment);
    }
}
