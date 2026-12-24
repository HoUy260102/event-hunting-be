package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.dto.TicketEmailMessage;
import com.example.event.exception.RetryableInProgressException;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.TicketMailService;
import com.example.event.service.TicketPdfService;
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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TicketEmailConsumerTest {

    @Mock
    private TicketPdfService ticketPdfService;

    @Mock
    private TicketMailService ticketMailService;

    @Mock
    private ConsumerIdempotencyService consumerIdempotencyService;

    @Mock
    private Acknowledgment acknowledgment;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private TicketEmailConsumer ticketEmailConsumer;

    @BeforeEach
    void setUp() {
        KafkaConsumerSupport consumerSupport = new KafkaConsumerSupport(objectMapper, consumerIdempotencyService);
        ticketEmailConsumer = new TicketEmailConsumer(ticketPdfService, ticketMailService, consumerSupport);
    }

    @Test
    @DisplayName("Should generate PDFs, send email, and ACK when EXECUTED using _outboxId")
    void onMessage_Executed_Ack() throws Exception {
        ConsumerRecord<String, String> record = sampleRecord("res-001", "outbox-1", 1L);

        when(ticketPdfService.generatePdf(any())).thenReturn(new byte[]{1, 2, 3});
        when(consumerIdempotencyService.executeIdempotently(
                eq("TICKET_EMAIL"), eq("outbox-1"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(7)), any()))
                .thenAnswer(inv -> {
                    Runnable action = inv.getArgument(4);
                    action.run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        ticketEmailConsumer.onMessage(record, acknowledgment);

        verify(ticketPdfService).generatePdf(any());
        verify(ticketMailService).sendAllTickets(anyList(), anyList());
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should skip sending and ACK when ALREADY_COMPLETED")
    void onMessage_AlreadyCompleted_AckWithoutResending() throws Exception {
        ConsumerRecord<String, String> record = sampleRecord("res-001", "outbox-2", 2L);

        when(consumerIdempotencyService.executeIdempotently(
                eq("TICKET_EMAIL"), eq("outbox-2"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(7)), any()))
                .thenReturn(IdempotencyExecutionResult.ALREADY_COMPLETED);

        ticketEmailConsumer.onMessage(record, acknowledgment);

        verifyNoInteractions(ticketPdfService, ticketMailService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should throw RetryableInProgressException and not ACK when IN_PROGRESS")
    void onMessage_InProgress_ThrowsRetryable() throws Exception {
        ConsumerRecord<String, String> record = sampleRecord("res-001", "outbox-3", 3L);

        when(consumerIdempotencyService.executeIdempotently(
                eq("TICKET_EMAIL"), eq("outbox-3"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(7)), any()))
                .thenReturn(IdempotencyExecutionResult.IN_PROGRESS);

        assertThrows(RetryableInProgressException.class,
                () -> ticketEmailConsumer.onMessage(record, acknowledgment));

        verifyNoInteractions(ticketPdfService, ticketMailService, acknowledgment);
    }

    @Test
    @DisplayName("Should propagate exception and not ACK when execution fails")
    void onMessage_Failure_ThrowsAndNoAck() throws Exception {
        ConsumerRecord<String, String> record = sampleRecord("res-001", "outbox-4", 4L);

        when(consumerIdempotencyService.executeIdempotently(
                eq("TICKET_EMAIL"), eq("outbox-4"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(7)), any()))
                .thenThrow(new RuntimeException("Mail error"));

        assertThrows(RuntimeException.class,
                () -> ticketEmailConsumer.onMessage(record, acknowledgment));

        verifyNoInteractions(acknowledgment);
    }

    private ConsumerRecord<String, String> sampleRecord(String reservationId, String outboxId, long offset) throws Exception {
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
        return new ConsumerRecord<>(
                KafkaTopicConfig.TICKET_EMAIL_TOPIC,
                0,
                offset,
                reservationId,
                objectMapper.writeValueAsString(payload));
    }
}
