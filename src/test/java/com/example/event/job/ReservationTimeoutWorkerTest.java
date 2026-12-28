package com.example.event.job;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.service.ReservationTimeoutScheduleService;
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
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReservationTimeoutWorkerTest {

    @Mock
    private ReservationTimeoutScheduleService reservationTimeoutScheduleService;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private ReservationTimeoutWorker worker;

    @Test
    @DisplayName("Should dispatch expired IDs to Kafka and remove from ZSET only after ACK")
    @SuppressWarnings("unchecked")
    void pollAndDispatch_Success_SendsAndRemovesFromZSet() throws Exception {
        when(reservationTimeoutScheduleService.findExpiredReservationIds(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of("res-1"));

        RecordMetadata metadata = new RecordMetadata(
                new TopicPartition(KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC, 0),
                0L, 0, 0L, 0, 0);
        SendResult<String, String> sendResult = new SendResult<>(null, metadata);
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(sendResult));

        worker.pollAndDispatch();

        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(captor.capture());
        ProducerRecord<String, String> sent = captor.getValue();
        assertEquals(KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC, sent.topic());
        assertEquals("res-1", sent.key());

        Map<String, String> payload = objectMapper.readValue(sent.value(), new TypeReference<>() {
        });
        assertEquals("res-1", payload.get("reservationId"));
        verify(reservationTimeoutScheduleService).remove("res-1");
    }

    @Test
    @DisplayName("Should keep ID in ZSET when Kafka send fails so next cycle retries")
    @SuppressWarnings("unchecked")
    void pollAndDispatch_KafkaFailure_DoesNotRemoveFromZSet() {
        when(reservationTimeoutScheduleService.findExpiredReservationIds(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of("res-1", "res-2"));

        CompletableFuture<SendResult<String, String>> failedFuture = new CompletableFuture<>();
        failedFuture.completeExceptionally(new RuntimeException("Kafka unavailable"));

        RecordMetadata metadata = new RecordMetadata(
                new TopicPartition(KafkaTopicConfig.RESERVATION_TIMEOUT_TOPIC, 1),
                0L, 0, 0L, 0, 0);
        SendResult<String, String> okResult = new SendResult<>(null, metadata);

        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(failedFuture)
                .thenReturn(CompletableFuture.completedFuture(okResult));

        worker.pollAndDispatch();

        verify(reservationTimeoutScheduleService, never()).remove("res-1");
        verify(reservationTimeoutScheduleService).remove("res-2");
    }
}
