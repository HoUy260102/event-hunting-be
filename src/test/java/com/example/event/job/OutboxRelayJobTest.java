package com.example.event.job;

import com.example.event.constant.OutboxStatus;
import com.example.event.entity.OutboxMessage;
import com.example.event.repository.OutboxMessageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OutboxRelayJobTest {

    @Mock
    private OutboxMessageRepository outboxMessageRepository;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private StreamOperations<String, Object, Object> streamOperations;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private OutboxRelayJob outboxRelayJob;

    @Test
    @DisplayName("Should attach _outboxId when relaying outbox message to Redis Stream")
    @SuppressWarnings("unchecked")
    void processOutboxMessages_AttachesOutboxId() {
        OutboxMessage msg = OutboxMessage.builder()
                .id("01OUTBOXID1234567890123456")
                .aggregateType("EVENT")
                .aggregateId("event-1")
                .eventType("SYNC_QDRANT")
                .destination("stream:event-qdrant-sync")
                .payload("{\"eventId\":\"event-1\",\"action\":\"UPSERT\"}")
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .maxRetries(5)
                .build();

        when(outboxMessageRepository.findPendingMessages(eq(OutboxStatus.PENDING), any(Pageable.class)))
                .thenReturn(List.of(msg));
        when(stringRedisTemplate.opsForStream()).thenReturn(streamOperations);
        when(streamOperations.add(eq("stream:event-qdrant-sync"), anyMap()))
                .thenReturn(RecordId.of("1-0"));

        outboxRelayJob.processOutboxMessages();

        ArgumentCaptor<Map<String, String>> fieldsCaptor = ArgumentCaptor.forClass(Map.class);
        verify(streamOperations).add(eq("stream:event-qdrant-sync"), fieldsCaptor.capture());

        Map<String, String> sentFields = fieldsCaptor.getValue();
        assertEquals("01OUTBOXID1234567890123456", sentFields.get("_outboxId"));
        assertEquals("event-1", sentFields.get("eventId"));
        assertEquals("UPSERT", sentFields.get("action"));
        assertEquals(OutboxStatus.COMPLETED, msg.getStatus());
        verify(outboxMessageRepository).save(msg);
    }
}
