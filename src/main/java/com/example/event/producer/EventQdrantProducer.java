package com.example.event.producer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.dto.EventSyncDTO;
import com.example.event.entity.Event;
import com.example.event.mapper.EventMapper;
import com.example.event.service.OutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class EventQdrantProducer {

    private final OutboxService outboxService;
    private final EventMapper eventMapper;

    public void syncEvent(Event event, String action) {
        if (event == null || event.getId() == null || event.getId().isBlank()) {
            return;
        }

        String eventId = event.getId().trim();
        try {
            EventSyncDTO eventSyncDTO = eventMapper.toSyncDTO(event, action);

            outboxService.publish("EVENT", eventId, "SYNC_QDRANT",
                    KafkaTopicConfig.EVENT_SEARCH_SYNC_TOPIC, eventSyncDTO);

            log.info("[QDRANT-PRODUCER] Đã queue sự kiện Outbox SYNC_QDRANT (eventId={}, action={}, version={})",
                    eventId, action, event.getVersion());

        } catch (Exception e) {
            log.error("[QDRANT-PRODUCER] Lỗi lưu sự kiện Outbox SYNC_QDRANT (eventId={}): {}",
                    eventId, e.getMessage(), e);
            throw new RuntimeException("Lỗi lưu sự kiện đồng bộ Qdrant vào Outbox", e);
        }
    }
}
