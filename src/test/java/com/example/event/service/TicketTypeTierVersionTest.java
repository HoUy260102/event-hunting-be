package com.example.event.service;

import com.example.event.constant.*;
import com.example.event.dto.request.UpdateTicketTierReq;
import com.example.event.dto.request.UpdateTicketTypeReq;
import com.example.event.entity.Show;
import com.example.event.entity.TicketTier;
import com.example.event.entity.TicketType;
import com.example.event.exception.AppException;
import com.example.event.mapper.SeatMapper;
import com.example.event.repository.SeatRepository;
import com.example.event.repository.ShowRepository;
import com.example.event.repository.TicketTierRepository;
import com.example.event.repository.TicketTypeRepository;
import com.example.event.service.Impl.TicketTierServiceImpl;
import com.example.event.service.Impl.TicketTypeServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TicketTypeTierVersionTest {

    @InjectMocks
    private TicketTypeServiceImpl ticketTypeService;

    @InjectMocks
    private TicketTierServiceImpl ticketTierService;

    @Mock private TicketTypeRepository ticketTypeRepository;
    @Mock private TicketTierRepository ticketTierRepository;
    @Mock private ShowRepository showRepository;
    @Mock private SeatRepository seatRepository;
    @Mock private SeatMapper seatMapper;

    private Show show;
    private TicketType type1;
    private TicketType type2;
    private TicketTier tier1;
    private TicketTier tier2;

    @BeforeEach
    void setUp() {
        show = new Show();
        show.setId("show-1");
        show.setStatus(ShowStatus.DRAFT);

        type1 = new TicketType();
        type1.setId("type-1");
        type1.setVersion(1L);
        type1.setName("VIP");
        type1.setTotalQuantity(100);
        type1.setReservedQuantity(0);
        type1.setSeatingType(SeatingType.STANDING);
        type1.setSectionId("sec-vip");
        type1.setStatus(TicketTypeStatus.ACTIVE);
        type1.setShow(show);

        type2 = new TicketType();
        type2.setId("type-2");
        type2.setVersion(3L);
        type2.setName("Standard");
        type2.setTotalQuantity(200);
        type2.setReservedQuantity(0);
        type2.setSeatingType(SeatingType.STANDING);
        type2.setSectionId("sec-std");
        type2.setStatus(TicketTypeStatus.ACTIVE);
        type2.setShow(show);

        LocalDateTime saleStart = LocalDateTime.of(2026, 12, 1, 9, 0);
        LocalDateTime saleEnd = LocalDateTime.of(2026, 12, 20, 23, 0);

        tier1 = new TicketTier();
        tier1.setId("tier-1");
        tier1.setVersion(2L);
        tier1.setName("Early Bird");
        tier1.setPrice(500_000L);
        tier1.setLimitQuantity(50);
        tier1.setSoldQuantity(0);
        tier1.setSaleStartTime(saleStart);
        tier1.setSaleEndTime(saleEnd);
        tier1.setDescription("Early");
        tier1.setStatus(TicketTierStatus.ACTIVE);
        tier1.setTicketType(type1);

        tier2 = new TicketTier();
        tier2.setId("tier-2");
        tier2.setVersion(4L);
        tier2.setName("Regular");
        tier2.setPrice(700_000L);
        tier2.setLimitQuantity(50);
        tier2.setSoldQuantity(0);
        tier2.setSaleStartTime(saleStart);
        tier2.setSaleEndTime(saleEnd);
        tier2.setDescription("Reg");
        tier2.setStatus(TicketTierStatus.ACTIVE);
        tier2.setTicketType(type1);

        when(ticketTypeRepository.findTicketTypesByShow_IdAndDeletedAtIsNull("show-1"))
                .thenReturn(List.of(type1, type2));
        when(ticketTypeRepository.findTicketTypeById("type-1")).thenReturn(type1);
        when(ticketTypeRepository.findTicketTypeById("type-2")).thenReturn(type2);

        when(ticketTierRepository.findTicketTiersByTicketType_IdAndDeletedAtIsNull("type-1"))
                .thenReturn(List.of(tier1, tier2));
        when(ticketTierRepository.findTicketTierById("tier-1")).thenReturn(tier1);
        when(ticketTierRepository.findTicketTierById("tier-2")).thenReturn(tier2);
    }

    @Test
    @DisplayName("updateTicketTypes: chỉ sửa 1 loại vé -> loại vé đó +1 version, loại vé kia giữ nguyên")
    void updateTicketTypes_onlyChangedTypeBumpsVersion() {
        UpdateTicketTypeReq req1 = new UpdateTicketTypeReq();
        req1.setId("type-1");
        req1.setVersion(1L);
        req1.setName("VIP Gold");
        req1.setTotalQuantity(100);
        req1.setSeatingType(SeatingType.STANDING);
        req1.setSectionId("sec-vip");

        UpdateTicketTypeReq req2 = new UpdateTicketTypeReq();
        req2.setId("type-2");
        req2.setVersion(3L);
        req2.setName("Standard");
        req2.setTotalQuantity(200);
        req2.setSeatingType(SeatingType.STANDING);
        req2.setSectionId("sec-std");

        when(ticketTypeRepository.claimVersion("type-1", 1L)).thenReturn(1);

        List<TicketType> result = ticketTypeService.updateTicketTypes(List.of(req1, req2), show, "admin-1");

        assertEquals(2, result.size());
        assertEquals(2L, type1.getVersion());
        assertEquals("VIP Gold", type1.getName());
        assertEquals(3L, type2.getVersion());
        verify(ticketTypeRepository).claimVersion("type-1", 1L);
        verify(ticketTypeRepository, never()).claimVersion(eq("type-2"), anyLong());
    }

    @Test
    @DisplayName("updateTicketTypes: lệch version hoặc CAS trả 0 -> ném CONCURRENT_UPDATE")
    void updateTicketTypes_staleOrLostRace_throwsConcurrentUpdate() {
        UpdateTicketTypeReq req1 = new UpdateTicketTypeReq();
        req1.setId("type-1");
        req1.setVersion(1L);
        req1.setName("VIP Changed");
        req1.setTotalQuantity(100);
        req1.setSeatingType(SeatingType.STANDING);
        req1.setSectionId("sec-vip");

        when(ticketTypeRepository.claimVersion("type-1", 1L)).thenReturn(0);

        AppException ex = assertThrows(AppException.class,
                () -> ticketTypeService.updateTicketTypes(List.of(req1), show, "admin-1"));
        assertEquals(ErrorCode.CONCURRENT_UPDATE, ex.getErrorCode());
    }

    @Test
    @DisplayName("updateTicketTiers: chỉ sửa giá tier-1 -> chỉ tier-1 tăng version, tier-2 giữ nguyên")
    void updateTicketTiers_onlyChangedTierBumpsVersion() {
        LocalDateTime saleStart = tier1.getSaleStartTime();
        LocalDateTime saleEnd = tier1.getSaleEndTime();

        UpdateTicketTierReq req1 = new UpdateTicketTierReq();
        req1.setId("tier-1");
        req1.setVersion(2L);
        req1.setName("Early Bird");
        req1.setPrice(450_000L);
        req1.setLimitQuantity(50);
        req1.setSaleStartTime(saleStart);
        req1.setSaleEndTime(saleEnd);
        req1.setDescription("Early");
        req1.setStatus(TicketTierStatus.ACTIVE);

        UpdateTicketTierReq req2 = new UpdateTicketTierReq();
        req2.setId("tier-2");
        req2.setVersion(4L);
        req2.setName("Regular");
        req2.setPrice(700_000L);
        req2.setLimitQuantity(50);
        req2.setSaleStartTime(saleStart);
        req2.setSaleEndTime(saleEnd);
        req2.setDescription("Reg");
        req2.setStatus(TicketTierStatus.ACTIVE);

        when(ticketTierRepository.claimVersion("tier-1", 2L)).thenReturn(1);

        List<TicketTier> result = ticketTierService.updateTicketTiers(List.of(req1, req2), type1, "admin-1");

        assertEquals(2, result.size());
        assertEquals(3L, tier1.getVersion());
        assertEquals(450_000L, tier1.getPrice());
        assertEquals(4L, tier2.getVersion());
        verify(ticketTierRepository).claimVersion("tier-1", 2L);
        verify(ticketTierRepository, never()).claimVersion(eq("tier-2"), anyLong());
    }

    @Test
    @DisplayName("updateTicketTiers: lệch version -> ném CONCURRENT_UPDATE ngay, không gọi claimVersion")
    void updateTicketTiers_staleVersion_throwsConcurrentUpdate() {
        UpdateTicketTierReq req1 = new UpdateTicketTierReq();
        req1.setId("tier-1");
        req1.setVersion(1L); // DB is 2L
        req1.setName("Early Bird");
        req1.setPrice(500_000L);
        req1.setLimitQuantity(50);
        req1.setSaleStartTime(tier1.getSaleStartTime());
        req1.setSaleEndTime(tier1.getSaleEndTime());
        req1.setDescription("Early");
        req1.setStatus(TicketTierStatus.ACTIVE);

        AppException ex = assertThrows(AppException.class,
                () -> ticketTierService.updateTicketTiers(List.of(req1), type1, "admin-1"));
        assertEquals(ErrorCode.CONCURRENT_UPDATE, ex.getErrorCode());
        verify(ticketTierRepository, never()).claimVersion(anyString(), anyLong());
    }
}
