package com.example.event.component;

import com.example.event.config.RedisStreamConfig;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.dto.TicketEmailMessage;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.TicketMailService;
import com.example.event.service.TicketPdfService;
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
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TicketEmailConsumerTest {

    @Mock
    private TicketPdfService ticketPdfService;

    @Mock
    private TicketMailService ticketMailService;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private StreamOperations<String, Object, Object> streamOperations;

    @Mock
    private ConsumerIdempotencyService consumerIdempotencyService;

    @InjectMocks
    private TicketEmailConsumer ticketEmailConsumer;

    @BeforeEach
    void setUp() {
        lenient().when(stringRedisTemplate.opsForStream()).thenReturn(streamOperations);
    }

    @Test
    @DisplayName("Should generate PDFs, send email, and ACK when EXECUTED using _outboxId")
    void onMessage_Executed_Ack() {
        MapRecord<String, String, String> record = sampleRecord("res-001", "outbox-1", "1-0");

        when(ticketPdfService.generatePdf(any())).thenReturn(new byte[]{1, 2, 3});
        when(consumerIdempotencyService.executeIdempotently(
                eq("TICKET_EMAIL"), eq("outbox-1"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(7)), any()))
                .thenAnswer(inv -> {
                    Runnable action = inv.getArgument(4);
                    action.run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        ticketEmailConsumer.onMessage(record);

        verify(ticketPdfService).generatePdf(any());
        verify(ticketMailService).sendAllTickets(anyList(), anyList());
        verify(streamOperations).acknowledge(
                RedisStreamConfig.STREAM_KEY, RedisStreamConfig.GROUP_NAME, RecordId.of("1-0"));
    }

    @Test
    @DisplayName("Should skip sending and ACK when ALREADY_COMPLETED")
    void onMessage_AlreadyCompleted_AckWithoutResending() {
        MapRecord<String, String, String> record = sampleRecord("res-001", "outbox-2", "2-0");

        when(consumerIdempotencyService.executeIdempotently(
                eq("TICKET_EMAIL"), eq("outbox-2"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(7)), any()))
                .thenReturn(IdempotencyExecutionResult.ALREADY_COMPLETED);

        ticketEmailConsumer.onMessage(record);

        verifyNoInteractions(ticketPdfService, ticketMailService);
        verify(streamOperations).acknowledge(
                RedisStreamConfig.STREAM_KEY, RedisStreamConfig.GROUP_NAME, RecordId.of("2-0"));
    }

    @Test
    @DisplayName("Should not ACK when IN_PROGRESS")
    void onMessage_InProgress_NoAck() {
        MapRecord<String, String, String> record = sampleRecord("res-001", "outbox-3", "3-0");

        when(consumerIdempotencyService.executeIdempotently(
                eq("TICKET_EMAIL"), eq("outbox-3"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(7)), any()))
                .thenReturn(IdempotencyExecutionResult.IN_PROGRESS);

        ticketEmailConsumer.onMessage(record);

        verifyNoInteractions(ticketPdfService, ticketMailService);
        verify(streamOperations, never()).acknowledge(anyString(), anyString(), any(RecordId.class));
    }

    @Test
    @DisplayName("Should not ACK when execution throws exception")
    void onMessage_Failure_NoAck() {
        MapRecord<String, String, String> record = sampleRecord("res-001", "outbox-4", "4-0");

        when(consumerIdempotencyService.executeIdempotently(
                eq("TICKET_EMAIL"), eq("outbox-4"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(7)), any()))
                .thenThrow(new RuntimeException("Mail error"));

        ticketEmailConsumer.onMessage(record);

        verify(streamOperations, never()).acknowledge(anyString(), anyString(), any(RecordId.class));
    }

    private MapRecord<String, String, String> sampleRecord(String reservationId, String outboxId, String recordId) {
        Map<String, String> payload = TicketEmailMessage.toBatchMap(
                reservationId,
                "RES-CODE",
                "user@example.com",
                "Nguyen Van A",
                List.of(TicketEmailMessage.builder()
                        .ticketId("t-1")
                        .reservationId(reservationId)
                        .eventName("Concert")
                        .build())
        );
        if (outboxId != null) {
            payload.put("_outboxId", outboxId);
        }
        return MapRecord.create(RedisStreamConfig.STREAM_KEY, payload).withId(RecordId.of(recordId));
    }
}
