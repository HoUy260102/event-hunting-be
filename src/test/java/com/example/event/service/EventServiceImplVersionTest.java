package com.example.event.service;

import com.example.event.config.security.SecurityUtils;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.EventStatus;
import com.example.event.constant.FileStatus;
import com.example.event.constant.FileType;
import com.example.event.dto.EventDTO;
import com.example.event.dto.request.UpdateEventReq;
import com.example.event.dto.request.UpdateEventStatusReq;
import com.example.event.entity.*;
import com.example.event.exception.AppException;
import com.example.event.mapper.EventMapper;
import com.example.event.producer.EventQdrantProducer;
import com.example.event.repository.*;
import com.example.event.service.Impl.EventServiceImpl;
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

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EventServiceImplVersionTest {

    @InjectMocks
    private EventServiceImpl eventService;

    @Mock private EventMapper eventMapper;
    @Mock private FileRepository fileRepository;
    @Mock private CategoryRepository categoryRepository;
    @Mock private ProvinceRepository provinceRepository;
    @Mock private ShowValidator showValidator;
    @Mock private SecurityUtils securityUtils;
    @Mock private EventRepository eventRepository;
    @Mock private ShowService showService;
    @Mock private ShowRepository showRepository;
    @Mock private FavoriteRepository favoriteRepository;
    @Mock private EventInteractionService eventInteractionService;
    @Mock private TicketRepository ticketRepository;
    @Mock private UserRepository userRepository;
    @Mock private ReservationRepository reservationRepository;
    @Mock private EventQdrantProducer eventQdrantProducer;
    @Mock private QdrantClientService qdrantClientService;

    private Event event;
    private UpdateEventReq req;

    @BeforeEach
    void setUp() {
        Province province = new Province();
        province.setId("prov-1");
        Category category = new Category();
        category.setId("cat-1");
        User user = new User();
        user.setId("user-1");

        File banner = activeImageFile("file-banner", "ev-1");
        File poster = activeImageFile("file-poster", "ev-1");
        File logo = activeImageFile("file-logo", "ev-1");

        event = new Event();
        event.setId("ev-1");
        event.setVersion(1L);
        event.setStatus(EventStatus.PUBLISHED);
        event.setName("Tech Conference 2026");
        event.setDescriptionHtml("<p>Details</p>");
        event.setDescriptionText("Details");
        event.setLocation("HCM");
        event.setAddress("123 Le Loi");
        event.setProvince(province);
        event.setCategory(category);
        event.setUser(user);
        event.setBanner(banner);
        event.setPoster(poster);
        event.setOrganizerLogo(logo);
        event.setOrganizerName("Org Name");
        event.setOrganizerInfo("Organizer information");

        req = new UpdateEventReq();
        req.setVersion(1L);
        req.setName("Tech Conference 2026");
        req.setDescriptionHtml("<p>Details</p>");
        req.setDescriptionText("Details");
        req.setLocation("HCM");
        req.setAddress("123 Le Loi");
        req.setProvinceId("prov-1");
        req.setCategoryId("cat-1");
        req.setUserId("user-1");
        req.setBannerId("file-banner");
        req.setPosterId("file-poster");
        req.setOrganizerLogoId("file-logo");
        req.setOrganizerName("Org Name");
        req.setOrganizerInfo("Organizer information");
        req.setMediaIds(Collections.emptyList());

        when(securityUtils.getCurrentUserId()).thenReturn("admin-1");
        when(eventRepository.findEventById("ev-1")).thenReturn(event);
        when(provinceRepository.findProvinceById("prov-1")).thenReturn(province);
        when(categoryRepository.findCategoryById("cat-1")).thenReturn(category);
        when(userRepository.findUserById("user-1")).thenReturn(user);
        when(fileRepository.findFileById("file-banner")).thenReturn(banner);
        when(fileRepository.findFileById("file-poster")).thenReturn(poster);
        when(fileRepository.findFileById("file-logo")).thenReturn(logo);
        when(fileRepository.findFilesByStatusAndReferenceId(FileStatus.ACTIVE, "ev-1"))
                .thenReturn(List.of(banner, poster, logo));
        when(eventMapper.toDTO(any(Event.class))).thenAnswer(inv -> {
            Event e = inv.getArgument(0);
            EventDTO dto = new EventDTO();
            dto.setId(e.getId());
            dto.setVersion(e.getVersion());
            return dto;
        });
    }

    private File activeImageFile(String id, String refId) {
        File file = new File();
        file.setId(id);
        file.setType(FileType.IMAGE);
        file.setStatus(FileStatus.ACTIVE);
        file.setReferenceId(refId);
        return file;
    }

    @Test
    @DisplayName("updateEvent không thay đổi dữ liệu -> giữ nguyên version, không gọi claimVersion")
    void updateEvent_noChanges_doesNotBumpVersion() {
        EventDTO result = eventService.updateEvent(req, "ev-1");

        assertEquals(1L, result.getVersion());
        verify(eventRepository, never()).claimVersion(anyString(), anyLong());
        verify(eventRepository, never()).saveAndFlush(any());
        verify(eventQdrantProducer, never()).syncEvent(any(), anyString());
    }

    @Test
    @DisplayName("updateEvent có thay đổi -> gọi CAS claimVersion và tăng version lên +1")
    void updateEvent_withChanges_claimsAndIncrementsVersion() {
        req.setName("Tech Conference Updated");
        when(eventRepository.claimVersion("ev-1", 1L)).thenReturn(1);
        when(eventRepository.saveAndFlush(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        EventDTO result = eventService.updateEvent(req, "ev-1");

        assertEquals(2L, result.getVersion());
        verify(eventRepository).claimVersion("ev-1", 1L);
        verify(eventRepository).saveAndFlush(event);
        verify(eventQdrantProducer).syncEvent(event, "UPSERT");
    }

    @Test
    @DisplayName("updateEvent lệch version -> ném CONCURRENT_UPDATE ngay")
    void updateEvent_staleVersion_throwsConcurrentUpdate() {
        req.setVersion(0L);

        AppException ex = assertThrows(AppException.class, () -> eventService.updateEvent(req, "ev-1"));

        assertEquals(ErrorCode.CONCURRENT_UPDATE, ex.getErrorCode());
        verify(eventRepository, never()).claimVersion(anyString(), anyLong());
        verify(eventRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("updateEvent CAS trả về 0 (xung đột đồng thời) -> ném CONCURRENT_UPDATE và không lưu")
    void updateEvent_casLostRace_throwsConcurrentUpdate() {
        req.setName("Concurrent Name");
        when(eventRepository.claimVersion("ev-1", 1L)).thenReturn(0);

        AppException ex = assertThrows(AppException.class, () -> eventService.updateEvent(req, "ev-1"));

        assertEquals(ErrorCode.CONCURRENT_UPDATE, ex.getErrorCode());
        verify(fileRepository, never()).activateFiles(anyList(), anyString());
        verify(eventRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("updateEventStatus đổi trạng thái -> gọi claimVersion và tăng version")
    void updateEventStatus_changesStatus_incrementsVersion() {
        event.setStatus(EventStatus.APPROVED);
        UpdateEventStatusReq statusReq = new UpdateEventStatusReq();
        statusReq.setStatus(EventStatus.PUBLISHED);

        when(eventRepository.claimVersion("ev-1", 1L)).thenReturn(1);
        when(eventRepository.saveAndFlush(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        eventService.updateEventStatus("ev-1", statusReq);

        assertEquals(2L, event.getVersion());
        verify(eventRepository).claimVersion("ev-1", 1L);
        verify(eventQdrantProducer).syncEvent(event, "UPSERT");
    }
}
