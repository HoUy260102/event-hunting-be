package com.example.event.service.Impl;

import com.example.event.constant.*;
import com.example.event.entity.Event;
import com.example.event.entity.Show;
import com.example.event.entity.TicketTier;
import com.example.event.entity.TicketType;
import com.example.event.exception.AppException;
import com.example.event.producer.EventQdrantProducer;
import com.example.event.repository.EventRepository;
import com.example.event.repository.ShowRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * Shared helper for syncing Show/TicketType/TicketTier stock to Redis and recalculating
 * Event schedule and minimum price without introducing circular service dependencies.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ShowSyncHelper {

    public static final String KEY_TYPE_TOTAL = "ticket_type:{show:%s}:%s:total";
    public static final String KEY_TYPE_RESERVED = "ticket_type:{show:%s}:%s:reserved";
    public static final String KEY_TIER_LIMIT = "ticket_tier:{show:%s}:%s:limit";
    public static final String KEY_TIER_RESERVED = "ticket_tier:{show:%s}:%s:reserved";

    private final ShowRepository showRepository;
    private final EventRepository eventRepository;
    private final EventQdrantProducer eventQdrantProducer;
    private final RedisTemplate<String, String> redisTemplate;

    public void updateEventScheduleAndMinPrice(Event event) {
        if (event == null) {
            return;
        }
        List<Show> shows = showRepository.findByEvent_IdAndDeletedAtIsNull(event.getId());
        if (shows.isEmpty()) {
            return;
        }

        LocalDateTime startTime = shows.stream()
                .filter(show -> show.getStatus() == ShowStatus.ACTIVE)
                .map(Show::getStartTime)
                .min(LocalDateTime::compareTo)
                .orElse(event.getStartTime());

        LocalDateTime endTime = shows.stream()
                .filter(show -> show.getStatus() == ShowStatus.ACTIVE)
                .map(Show::getEndTime)
                .max(LocalDateTime::compareTo)
                .orElse(event.getEndTime());

        Long minPrice = shows.stream()
                .filter(show -> show.getStatus() == ShowStatus.ACTIVE)
                .flatMap(show -> show.getTicketTypes().stream())
                .filter(type -> type.getStatus() == TicketTypeStatus.ACTIVE && type.getDeletedAt() == null)
                .flatMap(type -> type.getTicketTiers().stream())
                .filter(tier -> tier.getStatus() == TicketTierStatus.ACTIVE && tier.getDeletedAt() == null)
                .map(TicketTier::getPrice)
                .min(Long::compare)
                .orElse(event.getMinPrice());

        boolean hasScheduleOrPriceChanged = !Objects.equals(startTime, event.getStartTime())
                || !Objects.equals(endTime, event.getEndTime())
                || !Objects.equals(minPrice, event.getMinPrice());
        if (!hasScheduleOrPriceChanged) {
            return;
        }

        long currentVersion = event.getVersion() != null ? event.getVersion() : 0L;
        int updated = eventRepository.claimVersion(event.getId(), currentVersion);
        if (updated == 0) {
            log.warn("[EVENT] Xung đột phiên bản khi cập nhật thời gian sự kiện: eventId={}, expectedVersion={}",
                    event.getId(), currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        event.setVersion(currentVersion + 1L);
        event.setStartTime(startTime);
        event.setEndTime(endTime);
        event.setMinPrice(minPrice);
        Event savedEvent = eventRepository.saveAndFlush(event);

        if (savedEvent.getStatus() == EventStatus.PUBLISHED) {
            eventQdrantProducer.syncEvent(savedEvent, "UPSERT");
        }
    }

    public void syncShowStockToRedis(Show show) {
        if (show == null || show.getTicketTypes() == null) {
            return;
        }
        for (TicketType type : show.getTicketTypes()) {
            syncTicketTypeStockToRedis(show, type);
        }
        log.info("[SHOW] Đã đồng bộ dữ liệu Show {} lên Redis an toàn.", show.getId());
    }

    public void syncTicketTypeStockToRedis(Show show, TicketType type) {
        if (show == null || type == null || type.getDeletedAt() != null) {
            return;
        }
        if (show.getSeatMapType() == SeatMapType.SECTION_WITH_SEATS && type.getSeatingType() == SeatingType.SEATED) {
            return;
        }
        String showId = show.getId();
        String typeId = type.getId();
        int typeReserved = type.getReservedQuantity() != null ? type.getReservedQuantity() : 0;
        redisTemplate.opsForValue().set(
                String.format(KEY_TYPE_TOTAL, showId, typeId),
                String.valueOf(type.getTotalQuantity()));
        redisTemplate.opsForValue().setIfAbsent(
                String.format(KEY_TYPE_RESERVED, showId, typeId),
                String.valueOf(typeReserved));

        if (type.getTicketTiers() != null) {
            for (TicketTier tier : type.getTicketTiers()) {
                syncTicketTierStockToRedis(show, type, tier);
            }
        }
    }

    public void syncTicketTierStockToRedis(Show show, TicketType type, TicketTier tier) {
        if (show == null || type == null || tier == null || tier.getDeletedAt() != null) {
            return;
        }
        if (show.getSeatMapType() == SeatMapType.SECTION_WITH_SEATS && type.getSeatingType() == SeatingType.SEATED) {
            return;
        }
        String showId = show.getId();
        String tierId = tier.getId();
        int tierReserved = tier.getReservedQuantity() != null ? tier.getReservedQuantity() : 0;
        redisTemplate.opsForValue().set(
                String.format(KEY_TIER_LIMIT, showId, tierId),
                String.valueOf(tier.getLimitQuantity()));
        redisTemplate.opsForValue().setIfAbsent(
                String.format(KEY_TIER_RESERVED, showId, tierId),
                String.valueOf(tierReserved));
    }
}
