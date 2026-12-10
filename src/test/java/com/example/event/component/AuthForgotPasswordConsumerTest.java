package com.example.event.component;

import com.example.event.config.RedisStreamConfig;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.MailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthForgotPasswordConsumerTest {

    @Mock
    private MailService mailService;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private StreamOperations<String, Object, Object> streamOperations;

    @Mock
    private ConsumerIdempotencyService consumerIdempotencyService;

    @InjectMocks
    private AuthForgotPasswordConsumer authForgotPasswordConsumer;

    @BeforeEach
    void setUp() {
        lenient().when(stringRedisTemplate.opsForStream()).thenReturn(streamOperations);
    }

    @Test
    @DisplayName("Should send OTP email and ACK when EXECUTED using _outboxId")
    void onMessage_Executed_Ack() {
        MapRecord<String, String, String> record = MapRecord.create(
                RedisStreamConfig.FORGOT_PASSWORD_STREAM_KEY,
                Map.of("email", "a@example.com", "otp", "654321", "_outboxId", "outbox-f1")
        ).withId(RecordId.of("1-0"));

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_FORGOT_PASSWORD"), eq("outbox-f1"), eq(Duration.ofMinutes(1)), eq(Duration.ofMinutes(15)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        authForgotPasswordConsumer.onMessage(record);

        verify(mailService).sendForgotPasswordOtp("a@example.com", "654321");
        verify(streamOperations).acknowledge(
                RedisStreamConfig.FORGOT_PASSWORD_STREAM_KEY,
                RedisStreamConfig.FORGOT_PASSWORD_GROUP_NAME,
                RecordId.of("1-0"));
    }

    @Test
    @DisplayName("Should skip sending and ACK when ALREADY_COMPLETED")
    void onMessage_AlreadyCompleted_Ack() {
        MapRecord<String, String, String> record = MapRecord.create(
                RedisStreamConfig.FORGOT_PASSWORD_STREAM_KEY,
                Map.of("email", "a@example.com", "otp", "654321", "_outboxId", "outbox-f2")
        ).withId(RecordId.of("2-0"));

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_FORGOT_PASSWORD"), eq("outbox-f2"), eq(Duration.ofMinutes(1)), eq(Duration.ofMinutes(15)), any()))
                .thenReturn(IdempotencyExecutionResult.ALREADY_COMPLETED);

        authForgotPasswordConsumer.onMessage(record);

        verifyNoInteractions(mailService);
        verify(streamOperations).acknowledge(
                RedisStreamConfig.FORGOT_PASSWORD_STREAM_KEY,
                RedisStreamConfig.FORGOT_PASSWORD_GROUP_NAME,
                RecordId.of("2-0"));
    }

    @Test
    @DisplayName("Should not ACK when execution throws exception")
    void onMessage_Failure_NoAck() {
        MapRecord<String, String, String> record = MapRecord.create(
                RedisStreamConfig.FORGOT_PASSWORD_STREAM_KEY,
                Map.of("email", "a@example.com", "otp", "654321", "_outboxId", "outbox-f3")
        ).withId(RecordId.of("3-0"));

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_FORGOT_PASSWORD"), eq("outbox-f3"), eq(Duration.ofMinutes(1)), eq(Duration.ofMinutes(15)), any()))
                .thenThrow(new RuntimeException("SMTP error"));

        authForgotPasswordConsumer.onMessage(record);

        verify(streamOperations, never()).acknowledge(anyString(), anyString(), any(RecordId.class));
    }
}
