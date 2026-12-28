package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.ReservationStatus;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.DistributedLockService;
import com.example.event.service.ReservationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReservationTimeoutConsumerTest {

    @Mock
    private ConsumerIdempotencyService consumerIdempotencyService;

    @Mock
    private DistributedLockService distributedLockService;

    @Mock
    private TransactionTemplate transactionTemplate;

    @Mock
    private ReservationService reservationService;

    @Mock
    private Acknowledgment acknowledgment;

    private ReservationTimeoutConsumer consumer;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        KafkaConsumerSupport consumerSupport = new KafkaConsumerSupport(objectMapper, consumerIdempotencyService);
        consumer = new ReservationTimeoutConsumer(
                consumerSupport,
                consumerIdempotencyService,
                distributedLockService,
                transactionTemplate,
                reservationService);

        lenient().doAnswer(inv -> {
            ((Runnable) inv.getArgument(4)).run();
            return null;
        }).when(distributedLockService).executeWithLock(
                anyString(), anyLong(), anyLong(), any(), any(Runnable.class));

        lenient().doAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Consumer<TransactionStatus> action = inv.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    @Test
    @DisplayName("Should insert idempotency in transaction, release expired resources, and ACK")
    void onMessage_ValidPayload_MarksCompletedReleasesAndAcks() {
        when(consumerIdempotencyService.tryMarkCompletedInTransaction(
                eq("RESERVATION_TIMEOUT"), eq("res-1"), eq(Duration.ofDays(7))))
                .thenReturn(true);

        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC,
                0,
                1L,
                "res-1",
                "{\"reservationId\":\"res-1\"}");

        consumer.onMessage(record, acknowledgment);

        InOrder order = inOrder(
                distributedLockService,
                consumerIdempotencyService,
                reservationService,
                acknowledgment);
        order.verify(distributedLockService).executeWithLock(
                eq("RESERVATION_LOCK:res-1"),
                eq(2L),
                eq(10L),
                any(),
                any(Runnable.class));
        order.verify(consumerIdempotencyService).tryMarkCompletedInTransaction(
                "RESERVATION_TIMEOUT", "res-1", Duration.ofDays(7));
        order.verify(reservationService).releaseReservationResources(
                eq("res-1"),
                any(LocalDateTime.class),
                eq(ReservationStatus.EXPIRED),
                eq("timeout-consumer"));
        order.verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should skip releaseReservationResources when duplicate timeout message arrives and still ACK")
    void onMessage_Duplicate_SkipsReleaseAndAcks() {
        when(consumerIdempotencyService.tryMarkCompletedInTransaction(
                eq("RESERVATION_TIMEOUT"), eq("res-dup"), eq(Duration.ofDays(7))))
                .thenReturn(false);

        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC,
                0,
                2L,
                "res-dup",
                "{\"reservationId\":\"res-dup\"}");

        consumer.onMessage(record, acknowledgment);

        verifyNoInteractions(reservationService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should not ACK when releaseReservationResources throws error")
    void onMessage_ReleaseFailure_DoesNotAck() {
        when(consumerIdempotencyService.tryMarkCompletedInTransaction(
                eq("RESERVATION_TIMEOUT"), eq("res-err"), eq(Duration.ofDays(7))))
                .thenReturn(true);
        doThrow(new RuntimeException("Redis error"))
                .when(reservationService)
                .releaseReservationResources(eq("res-err"), any(), eq(ReservationStatus.EXPIRED), eq("timeout-consumer"));

        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC,
                0,
                3L,
                "res-err",
                "{\"reservationId\":\"res-err\"}");

        assertThrows(RuntimeException.class, () -> consumer.onMessage(record, acknowledgment));
        verify(acknowledgment, never()).acknowledge();
    }

    @Test
    @DisplayName("Should throw NonRetryableMessageException when reservationId is missing")
    void onMessage_MissingReservationId_ThrowsNonRetryable() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC,
                0,
                4L,
                "res-1",
                "{}");

        assertThrows(NonRetryableMessageException.class, () -> consumer.onMessage(record, acknowledgment));
        verifyNoInteractions(distributedLockService, transactionTemplate, reservationService);
        verify(acknowledgment, never()).acknowledge();
    }
}
