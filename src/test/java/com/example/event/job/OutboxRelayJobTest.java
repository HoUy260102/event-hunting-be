package com.example.event.job;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.OutboxStatus;
import com.example.event.entity.OutboxMessage;
import com.example.event.repository.OutboxMessageRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OutboxRelayJobTest {

    @Mock
    private OutboxMessageRepository outboxMessageRepository;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private OutboxRelayJob outboxRelayJob;

    @Test
    @DisplayName("Should attach _outboxId in payload and header when relaying outbox message to Kafka")
    @SuppressWarnings("unchecked")
    void processOutboxMessages_AttachesOutboxIdAndKey() throws Exception {
        OutboxMessage msg = OutboxMessage.builder()
                .id("01OUTBOXID1234567890123456")
                .aggregateType("EVENT")
                .aggregateId("event-1")
                .eventType("SYNC_QDRANT")
                .destination(KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC)
                .payload("{\"eventId\":\"event-1\",\"action\":\"UPSERT\"}")
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .maxRetries(5)
                .build();

        RecordMetadata metadata = new RecordMetadata(
                new TopicPartition(KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC, 1),
                0L, 0, 0L, 0, 0);
        SendResult<String, String> sendResult = new SendResult<>(null, metadata);

        when(outboxMessageRepository.findPendingMessages(eq(OutboxStatus.PENDING), any(Pageable.class)))
                .thenReturn(List.of(msg));
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(sendResult));

        outboxRelayJob.processOutboxMessages();

        ArgumentCaptor<ProducerRecord<String, String>> recordCaptor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(recordCaptor.capture());

        ProducerRecord<String, String> sentRecord = recordCaptor.getValue();
        assertEquals(KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC, sentRecord.topic());
        assertEquals("event-1", sentRecord.key());

        var header = sentRecord.headers().lastHeader(KafkaTopicConfig.HEADER_OUTBOX_ID);
        assertNotNull(header);
        assertEquals("01OUTBOXID1234567890123456", new String(header.value(), StandardCharsets.UTF_8));

        Map<String, String> sentFields = objectMapper.readValue(sentRecord.value(), new TypeReference<>() {
        });
        assertEquals("01OUTBOXID1234567890123456", sentFields.get("_outboxId"));
        assertEquals("event-1", sentFields.get("eventId"));
        assertEquals("UPSERT", sentFields.get("action"));
        assertEquals(OutboxStatus.COMPLETED, msg.getStatus());
        verify(outboxMessageRepository).save(msg);
    }

    @Test
    @DisplayName("Should increment retryCount and keep PENDING when Kafka send fails")
    @SuppressWarnings("unchecked")
    void processOutboxMessages_KafkaSendFails_IncrementsRetry() {
        OutboxMessage msg = OutboxMessage.builder()
                .id("01OUTBOXID1234567890123457")
                .aggregateType("EVENT")
                .aggregateId("event-2")
                .eventType("SYNC_QDRANT")
                .destination(KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC)
                .payload("{\"eventId\":\"event-2\",\"action\":\"UPSERT\"}")
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .maxRetries(5)
                .build();

        CompletableFuture<SendResult<String, String>> failedFuture = new CompletableFuture<>();
        failedFuture.completeExceptionally(new RuntimeException("Broker unavailable"));

        when(outboxMessageRepository.findPendingMessages(eq(OutboxStatus.PENDING), any(Pageable.class)))
                .thenReturn(List.of(msg));
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(failedFuture);

        outboxRelayJob.processOutboxMessages();

        assertEquals(OutboxStatus.PENDING, msg.getStatus());
        assertEquals(1, msg.getRetryCount());
        verify(outboxMessageRepository).save(msg);
    }
}
