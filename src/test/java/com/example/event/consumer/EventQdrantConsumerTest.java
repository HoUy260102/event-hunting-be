package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.EventStatus;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.dto.EventSyncDTO;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.exception.RetryableInProgressException;
import com.example.event.repository.EventRepository;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.DistributedLockService;
import com.example.event.service.QdrantClientService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EventQdrantConsumerTest {

    @Mock
    private QdrantClientService qdrantClientService;

    @Mock
    private EventRepository eventRepository;

    @Mock
    private DistributedLockService distributedLockService;

    @Mock
    private ConsumerIdempotencyService consumerIdempotencyService;

    @Mock
    private Acknowledgment acknowledgment;

    private EventQdrantConsumer eventQdrantConsumer;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        KafkaConsumerSupport consumerSupport = new KafkaConsumerSupport(objectMapper, consumerIdempotencyService);
        eventQdrantConsumer = new EventQdrantConsumer(
                qdrantClientService, eventRepository, distributedLockService, consumerSupport);

        lenient().doAnswer(inv -> {
            ((Runnable) inv.getArgument(4)).run();
            return null;
        }).when(distributedLockService).executeWithLock(anyString(), anyLong(), anyLong(), any(), any(Runnable.class));
    }

    @Test
    @DisplayName("Should throw NonRetryableMessageException and not ACK when JSON is invalid")
    void testOnMessage_InvalidJson_ThrowsNonRetryable() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC, 0, 1L, "ev-1", "{bad-json");

        assertThrows(NonRetryableMessageException.class,
                () -> eventQdrantConsumer.onMessage(record, acknowledgment));

        verifyNoInteractions(qdrantClientService, eventRepository, distributedLockService, acknowledgment);
    }

    @Test
    @DisplayName("Should throw NonRetryableMessageException when version is not numeric")
    void testOnMessage_InvalidVersion_ThrowsNonRetryable() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC,
                0,
                1L,
                "ev-1",
                "{\"eventId\":\"ev-1\",\"action\":\"UPSERT\",\"version\":\"abc\",\"_outboxId\":\"outbox-bad-ver\"}");

        assertThrows(NonRetryableMessageException.class,
                () -> eventQdrantConsumer.onMessage(record, acknowledgment));

        verifyNoInteractions(qdrantClientService, eventRepository, distributedLockService, acknowledgment);
    }

    @Test
    @DisplayName("Should upsert EventSyncDTO under Redisson lock using SELECT version and ACK when PUBLISHED")
    void testOnMessage_UpsertPublishedEvent() {
        String eventId = "01HP7Z9XYZABCDEF1234567890";
        String json = String.format(
                "{\"eventId\":\"%s\",\"action\":\"UPSERT\",\"version\":2,\"status\":\"PUBLISHED\","
                        + "\"deleted\":false,\"name\":\"Rock Night\",\"location\":\"HCM\",\"minPrice\":500000,"
                        + "\"startTime\":\"2026-12-30T19:00:00\",\"endTime\":\"2026-12-30T23:00:00\","
                        + "\"provinceId\":\"p-1\",\"provinceName\":\"Ho Chi Minh\","
                        + "\"categoryId\":\"c-1\",\"categoryName\":\"Music\","
                        + "\"posterId\":\"f-1\",\"posterUrl\":\"https://cdn/poster.jpg\",\"_outboxId\":\"outbox-q1\"}",
                eventId);
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC, 0, 2L, eventId, json);

        when(eventRepository.findVersionById(eventId)).thenReturn(2L);
        when(consumerIdempotencyService.executeIdempotently(
                eq("EVENT_QDRANT_SYNC"), eq("outbox-q1"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(1)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        eventQdrantConsumer.onMessage(record, acknowledgment);

        verify(distributedLockService).executeWithLock(
                eq("QDRANT_SYNC_LOCK:" + eventId), eq(5L), eq(30L),
                eq(ErrorCode.QDRANT_SYNC_LOCK_FAILED), any(Runnable.class));

        ArgumentCaptor<EventSyncDTO> eventSyncDTOCaptor = ArgumentCaptor.forClass(EventSyncDTO.class);
        verify(qdrantClientService).upsertEvent(eventSyncDTOCaptor.capture());
        verify(eventRepository, never()).findEventByIdForDetails(anyString());

        EventSyncDTO captured = eventSyncDTOCaptor.getValue();
        assertEquals(eventId, captured.getEventId());
        assertEquals("Rock Night", captured.getName());
        assertEquals("HCM", captured.getLocation());
        assertEquals(500000L, captured.getMinPrice());
        assertEquals(2L, captured.getVersion());
        assertEquals(EventStatus.PUBLISHED, captured.getStatus());
        assertEquals("Ho Chi Minh", captured.getProvinceName());
        assertEquals("Music", captured.getCategoryName());
        assertEquals("https://cdn/poster.jpg", captured.getPosterUrl());

        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should skip Qdrant sync and ACK when message version is older than DB version")
    void testOnMessage_StaleVersion_SkipsAndAcks() {
        String eventId = "01HP7Z9XYZABCDEF1234567890";
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC,
                0,
                3L,
                eventId,
                String.format(
                        "{\"eventId\":\"%s\",\"action\":\"DELETE\",\"version\":2,\"status\":\"CANCELLED\",\"_outboxId\":\"outbox-q2\"}",
                        eventId));

        when(eventRepository.findVersionById(eventId)).thenReturn(3L);
        when(consumerIdempotencyService.executeIdempotently(
                eq("EVENT_QDRANT_SYNC"), eq("outbox-q2"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(1)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        eventQdrantConsumer.onMessage(record, acknowledgment);

        verifyNoInteractions(qdrantClientService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should deleteEvent and ACK when action is DELETE and version matches DB")
    void testOnMessage_DeleteAction_VersionMatches_DeletesFromQdrant() {
        String eventId = "01HP7Z9XYZABCDEF1234567890";
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC,
                0,
                4L,
                eventId,
                String.format(
                        "{\"eventId\":\"%s\",\"action\":\"DELETE\",\"version\":3,\"status\":\"CANCELLED\",\"_outboxId\":\"outbox-q3\"}",
                        eventId));

        when(eventRepository.findVersionById(eventId)).thenReturn(3L);
        when(consumerIdempotencyService.executeIdempotently(
                eq("EVENT_QDRANT_SYNC"), eq("outbox-q3"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(1)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        eventQdrantConsumer.onMessage(record, acknowledgment);

        verify(qdrantClientService).deleteEvent(eventId);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should deleteEvent and ACK when DB event does not exist (hard delete)")
    void testOnMessage_MissingDbVersion_DeletesFromQdrant() {
        String eventId = "01HP7Z9XYZABCDEF1234567890";
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC,
                0,
                5L,
                eventId,
                String.format("{\"eventId\":\"%s\",\"action\":\"DELETE\",\"version\":3,\"_outboxId\":\"outbox-q4\"}",
                        eventId));

        when(eventRepository.findVersionById(eventId)).thenReturn(null);
        when(consumerIdempotencyService.executeIdempotently(
                eq("EVENT_QDRANT_SYNC"), eq("outbox-q4"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(1)), any()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return IdempotencyExecutionResult.EXECUTED;
                });

        eventQdrantConsumer.onMessage(record, acknowledgment);

        verify(qdrantClientService).deleteEvent(eventId);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should skip Qdrant call and ACK when ALREADY_COMPLETED")
    void testOnMessage_AlreadyCompleted_Ack() {
        String eventId = "01HP7Z9XYZABCDEF1234567890";
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC,
                0,
                6L,
                eventId,
                String.format("{\"eventId\":\"%s\",\"action\":\"UPSERT\",\"_outboxId\":\"outbox-q5\"}", eventId));

        when(consumerIdempotencyService.executeIdempotently(
                eq("EVENT_QDRANT_SYNC"), eq("outbox-q5"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(1)), any()))
                .thenReturn(IdempotencyExecutionResult.ALREADY_COMPLETED);

        eventQdrantConsumer.onMessage(record, acknowledgment);

        verifyNoInteractions(qdrantClientService, eventRepository, distributedLockService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("Should throw RetryableInProgressException and not ACK when IN_PROGRESS")
    void testOnMessage_InProgress_ThrowsRetryable() {
        String eventId = "01HP7Z9XYZABCDEF1234567890";
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC,
                0,
                7L,
                eventId,
                String.format("{\"eventId\":\"%s\",\"action\":\"UPSERT\",\"_outboxId\":\"outbox-q6\"}", eventId));

        when(consumerIdempotencyService.executeIdempotently(
                eq("EVENT_QDRANT_SYNC"), eq("outbox-q6"), eq(Duration.ofMinutes(2)), eq(Duration.ofDays(1)), any()))
                .thenReturn(IdempotencyExecutionResult.IN_PROGRESS);

        assertThrows(RetryableInProgressException.class,
                () -> eventQdrantConsumer.onMessage(record, acknowledgment));

        verifyNoInteractions(qdrantClientService, eventRepository, distributedLockService, acknowledgment);
    }
}
