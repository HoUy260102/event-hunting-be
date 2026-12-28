package com.example.event.service;

import com.example.event.config.security.SecurityUtils;
import com.example.event.constant.*;
import com.example.event.dto.ShowDTO;
import com.example.event.dto.request.UpdateShowReq;
import com.example.event.dto.request.UpdateTicketTierReq;
import com.example.event.dto.request.UpdateTicketTypeReq;
import com.example.event.entity.*;
import com.example.event.mapper.ShowMapper;
import com.example.event.producer.EventQdrantProducer;
import com.example.event.repository.*;
import com.example.event.service.Impl.ShowServiceImpl;
import com.example.event.validation.ShowValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ShowServiceImplVersionTest {

    @InjectMocks
    private ShowServiceImpl showService;

    @Mock private ShowRepository showRepository;
    @Mock private SecurityUtils securityUtils;
    @Mock private TicketTypeService ticketTypeService;
    @Mock private TicketTierService ticketTierService;
    @Mock private SeatService seatService;
    @Mock private TicketTypeRepository ticketTypeRepository;
    @Mock private TicketTierRepository ticketTierRepository;
    @Mock private SeatRepository seatRepository;
    @Mock private ShowMapper showMapper;
    @Mock private EventRepository eventRepository;
    @Mock private ShowValidator showValidator;
    @Mock private ReservationRepository reservationRepository;
    @Mock private EventQdrantProducer eventQdrantProducer;
    @Mock private RedisTemplate<String, String> redisTemplate;
    @Mock private ValueOperations<String, String> valueOperations;

    private Event event;
    private Show show;
    private TicketType ticketType;
    private TicketTier ticketTier;
    private UpdateShowReq showReq;

    @BeforeEach
    void setUp() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 30, 19, 0);
        LocalDateTime end = LocalDateTime.of(2026, 12, 30, 22, 0);

        event = new Event();
        event.setId("ev-1");
        event.setVersion(1L);
        event.setStatus(EventStatus.PUBLISHED);
        event.setStartTime(start);
        event.setEndTime(end);
        event.setMinPrice(100_000L);

        ticketTier = new TicketTier();
        ticketTier.setId("tier-1");
        ticketTier.setPrice(100_000L);
        ticketTier.setStatus(TicketTierStatus.ACTIVE);

        ticketType = new TicketType();
        ticketType.setId("type-1");
        ticketType.setStatus(TicketTypeStatus.ACTIVE);
        ticketType.setSeatingType(SeatingType.STANDING);
        ticketType.setTicketTiers(List.of(ticketTier));

        show = new Show();
        show.setId("show-1");
        show.setVersion(1L);
        show.setStatus(ShowStatus.DRAFT);
        show.setMinOrder(1);
        show.setMaxOrder(5);
        show.setStartTime(start);
        show.setEndTime(end);
        show.setSeatMapType(SeatMapType.NONE);
        show.setEvent(event);
        show.setTicketTypes(List.of(ticketType));

        UpdateTicketTierReq tierReq = new UpdateTicketTierReq();
        tierReq.setId("tier-1");
        tierReq.setPrice(100_000L);

        UpdateTicketTypeReq typeReq = new UpdateTicketTypeReq();
        typeReq.setId("type-1");
        typeReq.setTotalQuantity(50);
        typeReq.setTicketTiers(List.of(tierReq));

        showReq = new UpdateShowReq();
        showReq.setId("show-1");
        showReq.setVersion(1L);
        showReq.setStatus(ShowStatus.DRAFT);
        showReq.setMinOrder(1);
        showReq.setMaxOrder(5);
        showReq.setStartTime(start);
        showReq.setEndTime(end);
        showReq.setSeatMapType(SeatMapType.NONE);
        showReq.setTicketTypes(List.of(typeReq));

        when(securityUtils.getCurrentUserId()).thenReturn("admin-1");
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(showValidator.validateShowForUpdate(any())).thenReturn(new java.util.HashMap<>());
        when(eventRepository.findEventById("ev-1")).thenReturn(event);
        when(showRepository.findShowById("show-1")).thenReturn(show);
        when(ticketTypeService.updateTicketTypes(anyList(), any(), anyString())).thenReturn(List.of(ticketType));
        when(ticketTierService.updateTicketTiers(anyList(), any(), anyString())).thenReturn(List.of(ticketTier));
        when(seatService.updateUnassignedSeats(any(), anyInt(), anyString())).thenReturn(Collections.emptyList());
        when(showRepository.findByEvent_IdAndDeletedAtIsNull("ev-1")).thenReturn(List.of(show));
        when(showMapper.toDTO(any(Show.class))).thenAnswer(inv -> {
            Show s = inv.getArgument(0);
            ShowDTO dto = new ShowDTO();
            dto.setId(s.getId());
            dto.setVersion(s.getVersion());
            return dto;
        });
    }

    @Test
    @DisplayName("updateShow không đổi field của Show và không đổi time/price Event -> không tăng Show.version và Event.version")
    void updateShow_noShowOrEventChanges_doesNotBumpVersions() {
        ShowDTO result = showService.updateShow(showReq, "show-1", "ev-1");

        assertEquals(1L, result.getVersion());
        assertEquals(1L, event.getVersion());
        verify(showRepository, never()).claimVersion(anyString(), anyLong());
        verify(showRepository, never()).saveAndFlush(any());
        verify(eventRepository, never()).claimVersion(anyString(), anyLong());
        verify(eventRepository, never()).saveAndFlush(any());
        verify(eventQdrantProducer, never()).syncEvent(any(), anyString());
    }

    @Test
    @DisplayName("updateShow có đổi thông tin Show và Event minPrice đổi -> tăng cả Show.version và Event.version")
    void updateShow_showAndEventPriceChanged_bumpsBothVersions() {
        show.setStatus(ShowStatus.ACTIVE);
        showReq.setStatus(ShowStatus.ACTIVE);
        showReq.setMaxOrder(8);
        ticketTier.setPrice(80_000L);

        when(showRepository.claimVersion("show-1", 1L)).thenReturn(1);
        when(showRepository.saveAndFlush(any(Show.class))).thenAnswer(inv -> inv.getArgument(0));
        when(eventRepository.claimVersion("ev-1", 1L)).thenReturn(1);
        when(eventRepository.saveAndFlush(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        ShowDTO result = showService.updateShow(showReq, "show-1", "ev-1");

        assertEquals(2L, result.getVersion());
        assertEquals(2L, event.getVersion());
        assertEquals(80_000L, event.getMinPrice());
        verify(showRepository).claimVersion("show-1", 1L);
        verify(eventRepository).claimVersion("ev-1", 1L);
        verify(eventQdrantProducer).syncEvent(event, "UPSERT");
    }

    @Test
    @DisplayName("updateShowStatus giữ nguyên status cũ -> return sớm, không tăng version")
    void updateShowStatus_sameStatus_doesNotBumpVersion() {
        showService.updateShowStatus("show-1", ShowStatus.DRAFT);

        verify(showRepository, never()).claimVersion(anyString(), anyLong());
        verify(eventRepository, never()).claimVersion(anyString(), anyLong());
    }

    @Test
    @DisplayName("updateShowStatus đổi DRAFT -> ACTIVE và minPrice đổi -> tăng Show.version và chỉ cập nhật Event 1 lần")
    void updateShowStatus_activate_updatesShowAndEventOnce() {
        ticketTier.setPrice(75_000L);
        when(showRepository.claimVersion("show-1", 1L)).thenReturn(1);
        when(showRepository.saveAndFlush(any(Show.class))).thenAnswer(inv -> inv.getArgument(0));
        when(eventRepository.claimVersion("ev-1", 1L)).thenReturn(1);
        when(eventRepository.saveAndFlush(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        showService.updateShowStatus("show-1", ShowStatus.ACTIVE);

        assertEquals(2L, show.getVersion());
        assertEquals(2L, event.getVersion());
        verify(showRepository, times(1)).claimVersion("show-1", 1L);
        verify(eventRepository, times(1)).claimVersion("ev-1", 1L);
        verify(eventQdrantProducer, times(1)).syncEvent(event, "UPSERT");
    }
}
