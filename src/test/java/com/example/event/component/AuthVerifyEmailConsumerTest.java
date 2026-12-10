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
class AuthVerifyEmailConsumerTest {

    @Mock
    private MailService mailService;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private StreamOperations<String, Object, Object> streamOperations;

    @Mock
    private ConsumerIdempotencyService consumerIdempotencyService;

    @InjectMocks
    private AuthVerifyEmailConsumer authVerifyEmailConsumer;

    @BeforeEach
    void setUp() {
        lenient().when(stringRedisTemplate.opsForStream()).thenReturn(streamOperations);
    }

    @Test
    @DisplayName("Should send verify email and ACK when EXECUTED using _outboxId")
    void onMessage_Executed_Ack() {
        MapRecord<String, String, String> record = MapRecord.create(
                RedisStreamConfig.AUTH_STREAM_KEY,
                Map.of("email", "a@example.com", "verifyToken", "tok-123", "_outboxId", "outbox-v1")
        ).withId(RecordId.of("1-0"));

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_VERIFY_EMAIL"), eq("outbox-v1"), eq(Duration.ofMinutes(2)), eq(Duration.ofHours(24)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        authVerifyEmailConsumer.onMessage(record);

        verify(mailService).registerUser("tok-123", "a@example.com");
        verify(streamOperations).acknowledge(
                RedisStreamConfig.AUTH_STREAM_KEY, RedisStreamConfig.AUTH_GROUP_NAME, RecordId.of("1-0"));
    }

    @Test
    @DisplayName("Should skip sending and ACK when ALREADY_COMPLETED")
    void onMessage_AlreadyCompleted_Ack() {
        MapRecord<String, String, String> record = MapRecord.create(
                RedisStreamConfig.AUTH_STREAM_KEY,
                Map.of("email", "a@example.com", "verifyToken", "tok-123", "_outboxId", "outbox-v2")
        ).withId(RecordId.of("2-0"));

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_VERIFY_EMAIL"), eq("outbox-v2"), eq(Duration.ofMinutes(2)), eq(Duration.ofHours(24)), any()))
                .thenReturn(IdempotencyExecutionResult.ALREADY_COMPLETED);

        authVerifyEmailConsumer.onMessage(record);

        verifyNoInteractions(mailService);
        verify(streamOperations).acknowledge(
                RedisStreamConfig.AUTH_STREAM_KEY, RedisStreamConfig.AUTH_GROUP_NAME, RecordId.of("2-0"));
    }

    @Test
    @DisplayName("Should not ACK when IN_PROGRESS")
    void onMessage_InProgress_NoAck() {
        MapRecord<String, String, String> record = MapRecord.create(
                RedisStreamConfig.AUTH_STREAM_KEY,
                Map.of("email", "a@example.com", "verifyToken", "tok-123", "_outboxId", "outbox-v3")
        ).withId(RecordId.of("3-0"));

        when(consumerIdempotencyService.executeIdempotently(
                eq("AUTH_VERIFY_EMAIL"), eq("outbox-v3"), eq(Duration.ofMinutes(2)), eq(Duration.ofHours(24)), any()))
                .thenReturn(IdempotencyExecutionResult.IN_PROGRESS);

        authVerifyEmailConsumer.onMessage(record);

        verifyNoInteractions(mailService);
        verify(streamOperations, never()).acknowledge(anyString(), anyString(), any(RecordId.class));
    }
}
