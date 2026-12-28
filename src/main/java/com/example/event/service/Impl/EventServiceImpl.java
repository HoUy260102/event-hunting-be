package com.example.event.service.Impl;

import com.example.event.producer.EventQdrantProducer;
import com.example.event.config.security.SecurityUtils;
import com.example.event.constant.*;
import com.example.event.dto.*;
import com.example.event.dto.request.*;
import com.example.event.dto.response.KeysetPageResponse;
import com.example.event.entity.*;
import com.example.event.exception.AppException;
import com.example.event.mapper.EventMapper;
import com.example.event.projection.TicketStatProjection;
import com.example.event.repository.*;
import com.example.event.service.EventInteractionService;
import com.example.event.service.EventService;
import com.example.event.service.QdrantClientService;
import com.example.event.service.ShowService;
import com.example.event.specification.EventSpecification;
import com.example.event.util.DateUtil;
import com.example.event.validation.ShowValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class EventServiceImpl implements EventService {
    private final EventMapper eventMapper;
    private final FileRepository fileRepository;
    private final CategoryRepository categoryRepository;
    private final ProvinceRepository provinceRepository;
    private final ShowValidator showValidator;
    private final SecurityUtils securityUtils;
    private final EventRepository eventRepository;
    private final ShowService showService;
    private final ShowRepository showRepository;
    private final FavoriteRepository favoriteRepository;
    private final EventInteractionService eventInteractionService;

    private static final Map<EventStatus, List<EventStatus>> STATUS_TRANSITIONS = new HashMap<>();

    static {
        STATUS_TRANSITIONS.put(EventStatus.DRAFT, Arrays.asList(EventStatus.PENDING, EventStatus.CANCELLED));
        STATUS_TRANSITIONS.put(EventStatus.PENDING, Arrays.asList(EventStatus.DRAFT, EventStatus.CANCELLED));
        STATUS_TRANSITIONS.put(EventStatus.APPROVED, Arrays.asList(EventStatus.PUBLISHED, EventStatus.CANCELLED));
        STATUS_TRANSITIONS.put(EventStatus.PUBLISHED, Arrays.asList(EventStatus.CANCELLED));
        STATUS_TRANSITIONS.put(EventStatus.CANCELLED, Collections.emptyList());
        STATUS_TRANSITIONS.put(EventStatus.REJECTED, Arrays.asList(EventStatus.PENDING, EventStatus.DRAFT));
    }

    private final TicketRepository ticketRepository;
    private final UserRepository userRepository;
    private final ReservationRepository reservationRepository;
    private final EventQdrantProducer eventQdrantProducer;
    private final QdrantClientService qdrantClientService;

    @Override
    @Transactional
    public void createEvent(CreateEventReq createEventReq) {
        Map<String, String> errorDetails = new HashMap<>();
        List<String> fileIdsForUpdate = new ArrayList<>();

        // Check event có hop lệ
        Province province = provinceRepository.findProvinceById(createEventReq.getProvinceId());
        if (province == null) {
            errorDetails.put("provinceId", "Không tìm thấy tỉnh thành.");
        }
        Category category = categoryRepository.findCategoryById(createEventReq.getCategoryId());
        if (category == null) {
            errorDetails.put("categoryId", "Không tìm thấy chủ đề.");
        }
        // Check usrId có hop lệ
        User user = userRepository.findUserById(createEventReq.getUserId());
        if (user == null) {
            errorDetails.put("userId", "Không tìm thấy người sở hữu.");
        }
        File banner = fileRepository.findFileById(createEventReq.getBannerId());
        File poster = fileRepository.findFileById(createEventReq.getPosterId());
        File organizerLogo = fileRepository.findFileById(createEventReq.getOrganizerLogoId());
        if (banner == null) {
            errorDetails.put("bannerId", "Không tìm thấy được ảnh banner, vui lòng tải lại.");
        } else if (banner.getType() != FileType.IMAGE) {
            errorDetails.put("bannerId", "Banner phải là ảnh, vui lòng tải lại.");
        } else if (banner.getStatus() == FileStatus.PENDING) {
            errorDetails.put("bannerId", "Ảnh banner đang được tải lên, vui lòng đợi hoàn tất.");
        } else if (banner.getStatus() != FileStatus.UPLOADED) {
            errorDetails.put("bannerId", "Ảnh banner không hợp lệ hoặc đã bị xóa.");
        }
        if (poster == null) {
            errorDetails.put("posterId", "Không tìm thấy được ảnh poster, vui lòng tải lại.");
        } else if (poster.getType() != FileType.IMAGE) {
            errorDetails.put("posterId", "Poster phải là ảnh, vui lòng tải lại.");
        } else if (poster.getStatus() == FileStatus.PENDING) {
            errorDetails.put("posterId", "Ảnh poster đang được tải lên, vui lòng đợi hoàn tất.");
        } else if (poster.getStatus() != FileStatus.UPLOADED) {
            errorDetails.put("posterId", "Ảnh poster không hợp lệ hoặc đã bị xóa.");
        }
        if (organizerLogo == null) {
            errorDetails.put("organizerLogoId", "Không tìm thấy được ảnh logo nhà tổ chức, vui lòng tải lại.");
        } else if (organizerLogo.getType() != FileType.IMAGE) {
            errorDetails.put("organizerLogoId", "Logo ban tổ chức phải là ảnh, vui lòng tải lại.");
        } else if (organizerLogo.getStatus() == FileStatus.PENDING) {
            errorDetails.put("organizerLogoId", "Logo ban tổ chức đang được tải lên, vui lòng đợi hoàn tất.");
        } else if (organizerLogo.getStatus() != FileStatus.UPLOADED) {
            errorDetails.put("organizerLogoId", "Logo ban tổ chức không hợp lệ hoặc đã bị xóa.");
        }
        // Kiểm tra xem các media gửi lên từ phần mô tả có tồn tại và hợp lệ không
        if (createEventReq.getMediaIds() != null && !createEventReq.getMediaIds().isEmpty()) {
            List<File> medias = fileRepository.findAllById(createEventReq.getMediaIds());
            if (medias.size() != createEventReq.getMediaIds().size()) {
                errorDetails.put("descriptionHtml", "Một số hình ảnh/video trong phần mô tả không tồn tại.");
            } else {
                for (File media : medias) {
                    if (media.getStatus() == FileStatus.PENDING) {
                        errorDetails.put("descriptionHtml",
                                "Một số hình ảnh/video trong phần mô tả đang được tải lên, vui lòng đợi hoàn tất.");
                        break;
                    } else if (media.getStatus() != FileStatus.UPLOADED) {
                        errorDetails.put("descriptionHtml",
                                "Một số hình ảnh/video trong phần mô tả không hợp lệ hoặc đã được sử dụng.");
                        break;
                    }
                }
            }
        }
        // Check show validate
        Map<String, String> showErrorDetails = showValidator.validate(createEventReq.getShows());
        errorDetails.putAll(showErrorDetails);
        if (!errorDetails.isEmpty()) {
            log.warn("[EVENT] Xác thực tạo sự kiện thất bại: userId={}, errors={}", createEventReq.getUserId(),
                    errorDetails);
            throw new AppException(ErrorCode.EVENT_VALIDATION_ERROR, errorDetails);
        }

        // Tạo event
        Event event = new Event();
        event.setName(createEventReq.getName());
        event.setDescriptionHtml(createEventReq.getDescriptionHtml());
        event.setDescriptionText(createEventReq.getDescriptionText());
        event.setLocation(createEventReq.getLocation());
        event.setAddress(createEventReq.getAddress());
        event.setStatus(EventStatus.DRAFT);
        event.setUser(user);
        // Tìm thời gian nhỏ nhất giữa các show
        LocalDateTime startTime = createEventReq.getShows()
                .stream()
                .map((show) -> show.getStartTime())
                .min((t1, t2) -> t1.isBefore(t2) ? -1 : 1)
                .orElse(null);
        // Tìm thời gian kết thúc giữa các show
        LocalDateTime endTime = createEventReq.getShows()
                .stream()
                .map((show) -> show.getEndTime())
                .max((t1, t2) -> t1.isBefore(t2) ? -1 : 1)
                .orElse(null);
        // Tìm min price
        Long minPrice = createEventReq.getShows().stream()
                .flatMap((show) -> show.getTicketTypes().stream())
                .flatMap((type) -> type.getTicketTiers().stream())
                .map(tier -> tier.getPrice())
                .min(Long::compare)
                .orElse(0L);
        event.setStartTime(startTime);
        event.setEndTime(endTime);
        event.setMinPrice(minPrice);
        event.setProvince(province);
        event.setCategory(category);
        event.setBanner(banner);
        event.setPoster(poster);
        event.setOrganizerName(createEventReq.getOrganizerName());
        event.setOrganizerInfo(createEventReq.getOrganizerInfo());
        event.setOrganizerLogo(organizerLogo);

        String creatorId = securityUtils.getCurrentUserId();
        event.setCreatedAt(LocalDateTime.now());
        event.setCreatedBy(creatorId);
        event.setUpdatedAt(LocalDateTime.now());
        event.setUpdatedBy(creatorId);
        eventRepository.save(event);
        eventRepository.flush();
        // Logic sử lý file
        fileIdsForUpdate.add(banner.getId());
        fileIdsForUpdate.add(poster.getId());
        fileIdsForUpdate.add(organizerLogo.getId());
        if (createEventReq.getMediaIds() != null && !createEventReq.getMediaIds().isEmpty()) {
            fileIdsForUpdate.addAll(createEventReq.getMediaIds());
        }
        // Lưu file chuyển từ pending sang active
        if (fileIdsForUpdate.size() > 0)
            fileRepository.activateFiles(fileIdsForUpdate, event.getId());
        // Logic lưu shows
        showService.createShows(createEventReq.getShows(), event, creatorId);

        log.info("[EVENT] Tạo sự kiện thành công: eventId={}, name={}, creatorId={}, totalShows={}",
                event.getId(), event.getName(), creatorId,
                createEventReq.getShows() != null ? createEventReq.getShows().size() : 0);
    }

    @Override
    @Transactional
    public void updateEventStatus(String id, UpdateEventStatusReq req) {
        String updatorId = securityUtils.getCurrentUserId();
        Event event = Optional.ofNullable(eventRepository.findEventById(id))
                .orElseThrow(() -> new AppException(ErrorCode.EVENT_NOT_FOUND));
        if (event.getDeletedAt() != null) {
            throw new AppException(ErrorCode.EVENT_NOT_FOUND);
        }
        EventStatus oldStatus = event.getStatus();
        EventStatus newStatus = req.getStatus();
        if (oldStatus == newStatus)
            return;
        List<EventStatus> validNextStatuses = STATUS_TRANSITIONS.get(oldStatus);

        if (validNextStatuses == null || !validNextStatuses.contains(newStatus)) {
            log.warn("[EVENT] Chuyển đổi trạng thái sự kiện không hợp lệ: eventId={}, currentStatus={}, newStatus={}",
                    id, oldStatus, newStatus);
            throw new AppException(ErrorCode.INVALID_STATUS_TRANSITION);
        }

        if (newStatus == EventStatus.DRAFT) {
            boolean hasReservations = reservationRepository.existsByEventIdAndDeletedAtIsNull(id);
            if (hasReservations) {
                log.warn("[EVENT] Không thể chuyển sự kiện về DRAFT vì đã có đơn đặt vé: eventId={}", id);
                throw new AppException(ErrorCode.EVENT_HAS_RESERVATIONS_CANNOT_CHANGE_TO_DRAFT);
            }
        }

        long currentVersion = event.getVersion() != null ? event.getVersion() : 0L;
        int updated = eventRepository.claimVersion(event.getId(), currentVersion);
        if (updated == 0) {
            log.warn("[EVENT] Xung đột phiên bản khi cập nhật trạng thái sự kiện: eventId={}, expectedVersion={}",
                    id, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        event.setVersion(currentVersion + 1L);
        event.setStatus(newStatus);
        event.setUpdatedAt(LocalDateTime.now());
        event.setUpdatedBy(updatorId);
        Event savedEvent = eventRepository.saveAndFlush(event);
        log.info("[EVENT] Cập nhật trạng thái sự kiện: eventId={}, oldStatus={}, newStatus={}, version={}, updatorId={}",
                id, oldStatus, newStatus, savedEvent.getVersion(), updatorId);

        if (newStatus == EventStatus.PUBLISHED) {
            eventQdrantProducer.syncEvent(savedEvent, "UPSERT");
        } else if (oldStatus == EventStatus.PUBLISHED) {
            eventQdrantProducer.syncEvent(savedEvent, "DELETE");
        }
    }

    @Override
    @Transactional
    public void approveEvent(String id) {
        String updatorId = securityUtils.getCurrentUserId();
        Event event = Optional.ofNullable(eventRepository.findEventById(id))
                .orElseThrow(() -> new AppException(ErrorCode.EVENT_NOT_FOUND));

        if (event.getStatus() != EventStatus.PENDING) {
            log.warn("[EVENT] Từ chối duyệt sự kiện: eventId={} không ở trạng thái PENDING (hiện tại={})", id,
                    event.getStatus());
            throw new AppException(ErrorCode.EVENT_NOT_PENDING);
        }

        long currentVersion = event.getVersion() != null ? event.getVersion() : 0L;
        int updated = eventRepository.claimVersion(event.getId(), currentVersion);
        if (updated == 0) {
            log.warn("[EVENT] Xung đột phiên bản khi phê duyệt sự kiện: eventId={}, expectedVersion={}",
                    id, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        event.setVersion(currentVersion + 1L);
        event.setStatus(EventStatus.APPROVED);
        event.setRejectionReason(null);
        event.setReviewedAt(LocalDateTime.now());
        event.setReviewedBy(updatorId);
        eventRepository.save(event);
        log.info("[EVENT] Phê duyệt sự kiện thành công: eventId={}, reviewerId={}", id, updatorId);
    }

    @Override
    @Transactional
    public void rejectEvent(String eventId, RejectEventReq request) {
        String updatorId = securityUtils.getCurrentUserId();
        Event event = Optional.ofNullable(eventRepository.findEventById(eventId))
                .orElseThrow(() -> new AppException(ErrorCode.EVENT_NOT_FOUND));
        if (event.getStatus() != EventStatus.PENDING) {
            log.warn("[EVENT] Từ chối từ chối sự kiện: eventId={} không ở trạng thái PENDING (hiện tại={})", eventId,
                    event.getStatus());
            throw new AppException(ErrorCode.EVENT_NOT_PENDING);
        }

        long currentVersion = event.getVersion() != null ? event.getVersion() : 0L;
        int updated = eventRepository.claimVersion(event.getId(), currentVersion);
        if (updated == 0) {
            log.warn("[EVENT] Xung đột phiên bản khi từ chối sự kiện: eventId={}, expectedVersion={}",
                    eventId, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        event.setVersion(currentVersion + 1L);
        event.setStatus(EventStatus.REJECTED);
        event.setRejectionReason(request.getRejectionReason());
        event.setReviewedAt(LocalDateTime.now());
        event.setReviewedBy(updatorId);
        eventRepository.save(event);
        log.info("[EVENT] Từ chối sự kiện: eventId={}, reason={}, reviewerId={}",
                eventId, request.getRejectionReason(), updatorId);
    }

    @Override
    @Transactional
    public void submitEvent(String id) {
        String updatorId = securityUtils.getCurrentUserId();
        Event event = Optional.ofNullable(eventRepository.findEventById(id))
                .orElseThrow(() -> new AppException(ErrorCode.EVENT_NOT_FOUND));
        if (event.getStatus() != EventStatus.DRAFT && event.getStatus() != EventStatus.REJECTED) {
            log.warn("[EVENT] Không thể gửi duyệt sự kiện: eventId={} đang ở trạng thái không hợp lệ ({})", id,
                    event.getStatus());
            throw new AppException(ErrorCode.INVALID_STATUS_TRANSITION);
        }

        long currentVersion = event.getVersion() != null ? event.getVersion() : 0L;
        int updated = eventRepository.claimVersion(event.getId(), currentVersion);
        if (updated == 0) {
            log.warn("[EVENT] Xung đột phiên bản khi gửi duyệt sự kiện: eventId={}, expectedVersion={}",
                    id, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        event.setVersion(currentVersion + 1L);
        event.setStatus(EventStatus.PENDING);
        event.setUpdatedAt(LocalDateTime.now());
        event.setUpdatedBy(updatorId);
        eventRepository.save(event);
        log.info("[EVENT] Gửi yêu cầu duyệt sự kiện thành công: eventId={}, userId={}", id, updatorId);
    }

    @Override
    @Transactional
    public EventDTO updateEvent(UpdateEventReq updateEventReq, String id) {
        Map<String, String> errorDetails = new HashMap<>();
        String updatorId = securityUtils.getCurrentUserId();

        Event event = Optional.ofNullable(eventRepository.findEventById(id))
                .orElseThrow(() -> new AppException(ErrorCode.EVENT_NOT_FOUND));
        if (event.getDeletedAt() != null) {
            throw new AppException(ErrorCode.EVENT_NOT_FOUND);
        }

        long currentVersion = event.getVersion() != null ? event.getVersion() : 0L;
        if (updateEventReq.getVersion() != null && !Objects.equals(updateEventReq.getVersion(), currentVersion)) {
            log.warn(
                    "[EVENT] Xung đột phiên bản khi cập nhật sự kiện: eventId={}, expectedVersion={}, actualVersion={}",
                    id, updateEventReq.getVersion(), currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }

        // Check event có hợp lệ không
        Province province = provinceRepository.findProvinceById(updateEventReq.getProvinceId());
        if (province == null) {
            errorDetails.put("provinceId", "Không tìm thấy tỉnh thành.");
        }
        Category category = categoryRepository.findCategoryById(updateEventReq.getCategoryId());
        if (category == null) {
            errorDetails.put("categoryId", "Không tìm thấy chủ đề.");
        }
        User user = userRepository.findUserById(updateEventReq.getUserId());
        if (user == null) {
            errorDetails.put("userId", "Không tìm thấy người sở hữu.");
        }
        File banner = fileRepository.findFileById(updateEventReq.getBannerId());
        File poster = fileRepository.findFileById(updateEventReq.getPosterId());
        File organizerLogo = fileRepository.findFileById(updateEventReq.getOrganizerLogoId());
        if (banner == null) {
            errorDetails.put("bannerId", "Không tìm thấy được ảnh banner, vui lòng tải lại.");
        } else if (banner.getType() != FileType.IMAGE) {
            errorDetails.put("bannerId", "Banner phải là ảnh, vui lòng tải lại.");
        } else if (banner.getStatus() == FileStatus.PENDING) {
            errorDetails.put("bannerId", "Ảnh banner đang được tải lên, vui lòng đợi hoàn tất.");
        } else if (banner.getStatus() != FileStatus.UPLOADED
                && !(banner.getStatus() == FileStatus.ACTIVE && id.equals(banner.getReferenceId()))) {
            errorDetails.put("bannerId", "Ảnh banner không hợp lệ hoặc không thuộc sự kiện này.");
        }
        if (poster == null) {
            errorDetails.put("posterId", "Không tìm thấy được ảnh poster, vui lòng tải lại.");
        } else if (poster.getType() != FileType.IMAGE) {
            errorDetails.put("posterId", "Poster phải là ảnh, vui lòng tải lại.");
        } else if (poster.getStatus() == FileStatus.PENDING) {
            errorDetails.put("posterId", "Ảnh poster đang được tải lên, vui lòng đợi hoàn tất.");
        } else if (poster.getStatus() != FileStatus.UPLOADED
                && !(poster.getStatus() == FileStatus.ACTIVE && id.equals(poster.getReferenceId()))) {
            errorDetails.put("posterId", "Ảnh poster không hợp lệ hoặc không thuộc sự kiện này.");
        }
        if (organizerLogo == null) {
            errorDetails.put("organizerLogoId", "Không tìm thấy được ảnh logo nhà tổ chức, vui lòng tải lại.");
        } else if (organizerLogo.getType() != FileType.IMAGE) {
            errorDetails.put("organizerLogoId", "Logo ban tổ chức phải là ảnh, vui lòng tải lại.");
        } else if (organizerLogo.getStatus() == FileStatus.PENDING) {
            errorDetails.put("organizerLogoId", "Logo ban tổ chức đang được tải lên, vui lòng đợi hoàn tất.");
        } else if (organizerLogo.getStatus() != FileStatus.UPLOADED
                && !(organizerLogo.getStatus() == FileStatus.ACTIVE && id.equals(organizerLogo.getReferenceId()))) {
            errorDetails.put("organizerLogoId", "Logo ban tổ chức không hợp lệ hoặc không thuộc sự kiện này.");
        }
        // Kiểm tra xem các media gửi lên từ phần mô tả có tồn tại và hợp lệ không
        if (updateEventReq.getMediaIds() != null && !updateEventReq.getMediaIds().isEmpty()) {
            List<File> medias = fileRepository.findAllById(updateEventReq.getMediaIds());
            if (medias.size() != updateEventReq.getMediaIds().size()) {
                errorDetails.put("descriptionHtml", "Một số hình ảnh/video trong phần mô tả không tồn tại.");
            } else {
                for (File media : medias) {
                    if (media.getStatus() == FileStatus.PENDING) {
                        errorDetails.put("descriptionHtml",
                                "Một số hình ảnh/video trong phần mô tả đang được tải lên, vui lòng đợi hoàn tất.");
                        break;
                    } else if (media.getStatus() != FileStatus.UPLOADED
                            && !(media.getStatus() == FileStatus.ACTIVE && id.equals(media.getReferenceId()))) {
                        errorDetails.put("descriptionHtml",
                                "Một số hình ảnh/video trong phần mô tả không hợp lệ hoặc không thuộc sự kiện này.");
                        break;
                    }
                }
            }
        }

        if (!errorDetails.isEmpty()) {
            log.warn("[EVENT] Xác thực cập nhật sự kiện thất bại: eventId={}, errors={}", id, errorDetails);
            throw new AppException(ErrorCode.EVENT_VALIDATION_ERROR, errorDetails);
        }

        List<String> oldFileIds = fileRepository.findFilesByStatusAndReferenceId(FileStatus.ACTIVE, id).stream()
                .map(File::getId).collect(Collectors.toList());
        List<String> newFileIds = new ArrayList<>();
        if (updateEventReq.getMediaIds() != null) {
            newFileIds.addAll(updateEventReq.getMediaIds());
        }
        newFileIds.add(updateEventReq.getBannerId());
        newFileIds.add(updateEventReq.getPosterId());
        newFileIds.add(updateEventReq.getOrganizerLogoId());
        List<String> fileIdsForUpdate = extractIdsToUpdate(oldFileIds, newFileIds);
        List<String> fileIdsForDelete = extractIdsToDelete(oldFileIds, newFileIds);

        if (!hasEventInfoChanged(event, updateEventReq, fileIdsForUpdate, fileIdsForDelete)) {
            log.info("[EVENT] Không có thay đổi nào khi cập nhật sự kiện: eventId={}, version={}", id, currentVersion);
            return eventMapper.toDTO(event);
        }

        long expectedVersion = updateEventReq.getVersion() != null ? updateEventReq.getVersion() : currentVersion;
        int updated = eventRepository.claimVersion(event.getId(), expectedVersion);
        if (updated == 0) {
            log.warn("[EVENT] Xung đột phiên bản khi cập nhật sự kiện: eventId={}, expectedVersion={}, actualVersion={}",
                    id, expectedVersion, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        event.setVersion(expectedVersion + 1L);

        if (fileIdsForUpdate.size() > 0)
            fileRepository.activateFiles(fileIdsForUpdate, id);
        if (fileIdsForDelete.size() > 0)
            fileRepository.deleteFile(fileIdsForDelete, LocalDateTime.now());

        event.setName(updateEventReq.getName());
        event.setBanner(banner);
        event.setPoster(poster);
        event.setOrganizerLogo(organizerLogo);
        event.setDescriptionHtml(updateEventReq.getDescriptionHtml());
        event.setDescriptionText(updateEventReq.getDescriptionText());
        event.setLocation(updateEventReq.getLocation());
        event.setAddress(updateEventReq.getAddress());
        event.setCategory(category);
        event.setProvince(province);
        event.setUser(user);
        event.setOrganizerName(updateEventReq.getOrganizerName());
        event.setOrganizerInfo(updateEventReq.getOrganizerInfo());
        event.setUpdatedAt(LocalDateTime.now());
        event.setUpdatedBy(updatorId);
        Event savedEvent = eventRepository.saveAndFlush(event);
        log.info("[EVENT] Cập nhật thông tin sự kiện thành công: eventId={}, name={}, updatorId={}",
                savedEvent.getId(), savedEvent.getName(), updatorId);

        if (savedEvent.getStatus() == EventStatus.PUBLISHED) {
            eventQdrantProducer.syncEvent(savedEvent, "UPSERT");
        }

        return eventMapper.toDTO(savedEvent);
    }

    @Override
    @Transactional(readOnly = true)
    public EventDTO findEventById(String id) {
        Event event = Optional.ofNullable(eventRepository.findEventByIdForDetails(id))
                .orElseThrow(() -> new AppException(ErrorCode.EVENT_NOT_FOUND));
        return eventMapper.toDTO(event);
    }

    @Override
    @Transactional
    public EventInfoDTO findEventInfoById(String id) {
        String userId = securityUtils.getCurrentUserId();
        Event event = Optional.ofNullable(eventRepository.findEventByIdForDetails(id))
                .orElseThrow(() -> new AppException(ErrorCode.EVENT_NOT_FOUND));
        if (event.getDeletedAt() != null) {
            throw new AppException(ErrorCode.EVENT_NOT_FOUND);
        }
        List<Show> shows = event.getShows();
        shows.forEach(show -> {
            show.getTicketTypes().forEach(type -> {
                type.getTicketTiers().size();
                type.getSeats().size();
            });
        });
        event.setShows(shows);
        if (userId != null && !userId.isEmpty())
            eventInteractionService.addInteraction(id, userId, InteractionType.VIEW);
        return eventMapper.toInfoDTO(event);
    }

    private List<String> extractIdsToUpdate(List<String> oldIds, List<String> newIds) {
        List<String> idsForUpdate = new ArrayList<>();
        Set<String> markedIds = oldIds.stream().collect(Collectors.toSet());
        for (String id : newIds) {
            if (!markedIds.contains(id)) {
                idsForUpdate.add(id);
            }
        }
        return idsForUpdate;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<EventDTO> getEventSearchForAdmin(EventSearchReq req) {
        Pageable pageable = PageRequest.of(req.getPage() - 1, req.getSize());
        Specification<Event> spec = buildSearchSpecification(req).and(EventSpecification.fetchDetails());
        Page<Event> events = eventRepository.findAll(spec, pageable);
        return events.map(eventMapper::toDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<EventDTO> getEventSearchForMe(EventSearchReq req) {
        String userId = securityUtils.getCurrentUserId();
        Pageable pageable = PageRequest.of(req.getPage() - 1, req.getSize());
        Specification<Event> spec = buildSearchSpecification(req)
                .and(EventSpecification.hasUserId(userId))
                .and(EventSpecification.fetchDetails());
        Page<Event> events = eventRepository.findAll(spec, pageable);
        return events.map(eventMapper::toDTO);
    }

    private Specification<Event> buildSearchSpecification(EventSearchReq req) {
        Specification<Event> spec = (root, query, cb) -> cb.conjunction();
        if (req.getKeyword() != null && !req.getKeyword().isEmpty()) {
            spec = spec.and(Specification.anyOf(EventSpecification.hasName(req.getKeyword()),
                    EventSpecification.hasLocation(req.getKeyword()),
                    EventSpecification.hasId(req.getKeyword()),
                    EventSpecification.hasOrganizerName(req.getKeyword())));
        }
        if (req.getCategoryId() != null && !req.getCategoryId().equals("")) {
            spec = spec.and(EventSpecification.hasCategoryId(req.getCategoryId()));
        }
        if (req.getProvinceId() != null && !req.getProvinceId().equals("")) {
            spec = spec.and(EventSpecification.hasProvinceId(req.getProvinceId()));
        }
        String status = req.getStatus().toUpperCase();
        switch (status) {
            case "DELETED":
                spec = spec.and(EventSpecification.isDeleted());
                break;
            case "ALL":
                spec = spec.and(EventSpecification.isNotDeleted());
                break;
            case "DRAFT":
            case "PENDING":
            case "APPROVED":
            case "PUBLISHED":
            case "CANCELLED":
            case "REJECTED":
                spec = spec.and(EventSpecification.hasStatus(EventStatus.valueOf(status)));
                break;
            case "UPCOMING":
                spec = spec.and(EventSpecification.isUpcoming());
                break;
            case "HAPPENING":
                spec = spec.and(EventSpecification.isHappening());
                break;
            case "FINISHED":
                spec = spec.and(EventSpecification.isFinished());
                break;
            default:
                spec = spec.and(EventSpecification.isNotDeleted());
                break;
        }
        return spec;
    }

    @Override
    @Transactional(readOnly = true)
    public KeysetPageResponse<EventSearchPublicDTO, String> getEventSearchPublic(EventSearchPublicReq req) {
        // Tìm kiếm sự kiện công khai sử dụng Qdrant Hybrid Search (Vector + Sparse BM25 + Payload Filter)
        return qdrantClientService.searchHybrid(req);
    }

    /**
     * Tìm kiếm sự kiện public bằng MySQL (JPA Specification + Fulltext).
     * Hàm này hiện không dùng, được tách riêng để lưu lại logic tìm kiếm cũ làm dự phòng.
     */
    @Override
    @Transactional(readOnly = true)
    public KeysetPageResponse<EventSearchPublicDTO, String> getEventSearchPublicWithMySQL(EventSearchPublicReq req) {
        String userId = securityUtils.getCurrentUserId();
        LocalDateTime now = LocalDateTime.now();
        List<EventStatus> targetStatuses = req.getStatuses();
        if (targetStatuses == null || targetStatuses.isEmpty()) {
            targetStatuses = Arrays.asList(EventStatus.APPROVED, EventStatus.PUBLISHED, EventStatus.CANCELLED);
        }
        Specification<Event> spec = Specification.where(EventSpecification.isNotDeleted())
                .and(EventSpecification.hasStatusIn(targetStatuses));
        // Search full text;
        List<String> fullTextSearchEventIds = Collections.emptyList();
        if (req.getKeyword() != null && !req.getKeyword().isEmpty()) {
            String processedKey = Arrays.stream(req.getKeyword().trim().split("\\s+"))
                    .collect(Collectors.joining(" "));
            fullTextSearchEventIds = eventRepository.searchFullTextBoolean(processedKey)
                    .stream()
                    .map(event -> event.getId())
                    .collect(Collectors.toList());
        }
        if (req.getKeyword() != null && !req.getKeyword().isEmpty()) {
            spec = spec.and(EventSpecification.hasIdIn(fullTextSearchEventIds));
        }
        if (req.getProvinceId() != null) {
            spec = spec.and(EventSpecification.hasProvinceId(req.getProvinceId()));
        }
        if (req.getCategoryIds() != null && req.getCategoryIds().size() > 0) {
            spec = spec.and(EventSpecification.hasCategoryIds(req.getCategoryIds()));
        }
        if (req.getStartTime() != null || req.getEndTime() != null) {
            spec = spec.and(EventSpecification.isBetweenDates(req.getStartTime(), req.getEndTime()));
        }
        if (req.getMinPrice() != null) {
            spec = spec.and(EventSpecification.hasMinPrice(req.getMinPrice()));
        }
        if (req.getNextId() != null) {
            spec = spec.and(EventSpecification.hasNextId(req.getNextId()));
        }
        spec = spec.and(EventSpecification.orderByStatusAndDate(now))
                .and(EventSpecification.fetchDetails());
        int pageSize = (req.getSize() != null) ? req.getSize() : 8;
        Pageable pageable = PageRequest.of(0, pageSize);
        Slice<Event> eventSlice = eventRepository.findAll(spec, pageable);
        List<EventSearchPublicDTO> dtos = eventSlice.getContent().stream()
                .map(eventMapper::toSearchPublicDTO)
                .collect(Collectors.toList());

        // Map isSaved vào mỗi event
        if (userId != null && !dtos.isEmpty()) {
            List<String> eventIds = dtos.stream()
                    .map(EventSearchPublicDTO::getId)
                    .collect(Collectors.toList());
            // Lấy danh sách ID các event đã được user này save
            Set<String> savedEventIds = favoriteRepository.findSavedEventIds(userId, eventIds);
            // Map ngược lại vào DTO
            dtos.forEach(dto -> {
                if (savedEventIds.contains(dto.getId())) {
                    dto.setIsSaved(true);
                } else {
                    dto.setIsSaved(false);
                }
            });
        }

        String nextKeysetId = eventSlice.hasNext() ? dtos.get(dtos.size() - 1).getId() : null;
        return new KeysetPageResponse<>(
                dtos,
                nextKeysetId,
                eventSlice.hasNext());
    }

    @Override
    public EventSummaryDTO getEventSummaryById(String eventId) {
        Event event = Optional.ofNullable(eventRepository.findEventByIdForDetails(eventId))
                .orElseThrow(() -> new AppException(ErrorCode.EVENT_NOT_FOUND));
        if (event.getDeletedAt() != null) {
            throw new AppException(ErrorCode.EVENT_NOT_FOUND);
        }

        if (event.getUser() != null) {
            securityUtils.canAccessThisResource(event.getUser().getId());
        } else {
            securityUtils.canAccessThisResource("");
        }

        List<TicketStatProjection> rows = ticketRepository.getStatByEvent(eventId);

        if (rows.isEmpty()) {
            return EventSummaryDTO.builder()
                    .id(event.getId())
                    .name(event.getName())
                    .location(event.getLocation())
                    .address(event.getAddress())
                    .startTime(event.getStartTime())
                    .endTime(event.getEndTime())
                    .posterUrl(event.getPoster() != null ? event.getPoster().getUrl() : null)
                    .status(event.getStatus())
                    .totalAmount(0L)
                    .discountAmount(0L)
                    .totalFinalAmount(0L)
                    .totalQuantity(0)
                    .soldQuantity(0)
                    .shows(Collections.emptyList())
                    .build();
        }

        // Lấy thông tin event từ row đầu (mọi row đều có cùng event info)
        TicketStatProjection firstRow = rows.get(0);

        Map<String, Map<String, List<TicketStatProjection>>> showMap = rows.stream()
                .collect(Collectors.groupingBy(
                        TicketStatProjection::getShowId,
                        LinkedHashMap::new,
                        Collectors.groupingBy(
                                TicketStatProjection::getTicketTypeId,
                                LinkedHashMap::new,
                                Collectors.toList())));

        // ── Build ShowSummaryDTO list ──────────────────────
        List<ShowSummaryDTO> shows = showMap.entrySet().stream()
                .map(showEntry -> {
                    Map<String, List<TicketStatProjection>> typeMap = showEntry.getValue();

                    // Đại diện show: lấy row đầu tiên của show này
                    TicketStatProjection showRow = typeMap.values().iterator().next().get(0);

                    // ── Build TicketTypeSummaryDTO list ───
                    List<TicketTypeSummaryDTO> ticketTypes = typeMap.entrySet().stream()
                            .map(typeEntry -> {
                                List<TicketStatProjection> tierRows = typeEntry.getValue();
                                TicketStatProjection typeRow = tierRows.get(0);

                                // ── Build TicketTierSummaryDTO list ───
                                List<TicketTierSummaryDTO> tiers = tierRows.stream()
                                        .map(r -> TicketTierSummaryDTO.builder()
                                                .id(r.getTicketTierId())
                                                .name(r.getTicketTierName())
                                                .limitQuantity(r.getTicketTierLimitQuantity())
                                                .soldQuantity(r.getTicketTierSoldQuantity())
                                                .reservedQuantity(r.getTicketTierReservedQuantity())
                                                .totalPrice(r.getTicketTierTotalPrice())
                                                .discountAmount(r.getTicketTierTotalDiscountAmount())
                                                .finalPrice(r.getTicketTierFinalPrice())
                                                .unitPrice(r.getTicketTierUnitPrice())
                                                .adminStatus(r.getTicketTierStatus())
                                                .build())
                                        .collect(Collectors.toList());

                                // Tổng hợp tiền TicketType = sum các tier
                                Long ttTotalPrice = tiers.stream()
                                        .mapToLong(t -> t.getTotalPrice() != null ? t.getTotalPrice() : 0L).sum();
                                Long ttDiscount = tiers.stream()
                                        .mapToLong(t -> t.getDiscountAmount() != null ? t.getDiscountAmount() : 0L)
                                        .sum();
                                Long ttFinalPrice = tiers.stream()
                                        .mapToLong(t -> t.getFinalPrice() != null ? t.getFinalPrice() : 0L).sum();

                                return TicketTypeSummaryDTO.builder()
                                        .id(typeRow.getTicketTypeId())
                                        .name(typeRow.getTypeTypeName())
                                        .totalQuantity(typeRow.getTicketTypeTotalQuantity())
                                        .soldQuantity(typeRow.getTicketTypeSoldQuantity())
                                        .reservedQuantity(typeRow.getTicketTypeReservedQuantity())
                                        .availableQuantity(typeRow.getTicketTypeAvailableQuantity())
                                        .totalPrice(ttTotalPrice)
                                        .discountAmount(ttDiscount)
                                        .finalPrice(ttFinalPrice)
                                        .adminStatus(typeRow.getTicketTypeStatus())
                                        .businessStatus(typeRow.getTicketTypeStatus())
                                        .ticketTiers(tiers)
                                        .build();
                            })
                            .collect(Collectors.toList());

                    // Tổng hợp Show = sum các ticketType
                    Integer showTotalQty = ticketTypes.stream()
                            .mapToInt(t -> t.getTotalQuantity() != null ? t.getTotalQuantity() : 0).sum();
                    Integer showSoldQty = ticketTypes.stream()
                            .mapToInt(t -> t.getSoldQuantity() != null ? t.getSoldQuantity() : 0).sum();
                    Long showTotal = ticketTypes.stream()
                            .mapToLong(t -> t.getTotalPrice() != null ? t.getTotalPrice() : 0L).sum();
                    Long showDiscount = ticketTypes.stream()
                            .mapToLong(t -> t.getDiscountAmount() != null ? t.getDiscountAmount() : 0L).sum();
                    Long showFinal = ticketTypes.stream()
                            .mapToLong(t -> t.getFinalPrice() != null ? t.getFinalPrice() : 0L).sum();

                    return ShowSummaryDTO.builder()
                            .id(showRow.getShowId())
                            .startDay(String.valueOf(showRow.getShowStartDay()))
                            .startMonth(DateUtil.convertMonth(showRow.getShowStartMonth(), "en"))
                            .startTime(showRow.getShowStartTime())
                            .endTime(showRow.getShowEndTime())
                            .status(showRow.getShowStatus())
                            .totalQuantity(showTotalQty)
                            .soldQuantity(showSoldQty)
                            .totalAmount(showTotal)
                            .discountAmount(showDiscount)
                            .totalFinalAmount(showFinal)
                            .ticketTypes(ticketTypes)
                            .build();
                })
                .collect(Collectors.toList());

        // Tổng hợp Event = sum các show
        Long eventTotalAmount = shows.stream().mapToLong(s -> s.getTotalAmount() != null ? s.getTotalAmount() : 0L)
                .sum();
        Long eventDiscountAmount = shows.stream()
                .mapToLong(s -> s.getDiscountAmount() != null ? s.getDiscountAmount() : 0L).sum();
        Long eventFinalAmount = shows.stream()
                .mapToLong(s -> s.getTotalFinalAmount() != null ? s.getTotalFinalAmount() : 0L).sum();
        Integer eventTotalQty = shows.stream().mapToInt(s -> s.getTotalQuantity() != null ? s.getTotalQuantity() : 0)
                .sum();
        Integer eventSoldQty = shows.stream().mapToInt(s -> s.getSoldQuantity() != null ? s.getSoldQuantity() : 0)
                .sum();

        return EventSummaryDTO.builder()
                .id(firstRow.getEventId())
                .name(firstRow.getEventName())
                .location(firstRow.getEventLocation())
                .address(firstRow.getEventAddress())
                .startTime(firstRow.getEventStartTime())
                .endTime(firstRow.getEventEndTime())
                .posterUrl(firstRow.getEventPosterUrl())
                .status(firstRow.getEventStatus())
                .totalAmount(eventTotalAmount)
                .discountAmount(eventDiscountAmount)
                .totalFinalAmount(eventFinalAmount)
                .totalQuantity(eventTotalQty)
                .soldQuantity(eventSoldQty)
                .shows(shows)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public KeysetPageResponse<EventSearchPublicDTO, String> getMyFavoriteEvents(BaseKeysetReq req) {
        String userId = securityUtils.getCurrentUserId();

        int pageSize = (req.getSize() != null) ? req.getSize() : 8;
        Pageable pageable = PageRequest.of(0, pageSize);

        List<EventStatus> targetStatuses = req.getStatuses();
        if (targetStatuses == null || targetStatuses.isEmpty()) {
            targetStatuses = Arrays.asList(EventStatus.APPROVED, EventStatus.PUBLISHED, EventStatus.CANCELLED);
        }

        // Lấy dữ liệu
        Slice<Favorite> favoriteSlice = favoriteRepository.findMyFavoritesKeyset(
                userId,
                req.getNextId(),
                targetStatuses,
                pageable);

        // Map sang DTO
        List<EventSearchPublicDTO> dtos = favoriteSlice.getContent().stream()
                .map(f -> {
                    EventSearchPublicDTO dto = eventMapper.toSearchPublicDTO(f.getEvent());
                    dto.setIsSaved(true);
                    return dto;
                })
                .collect(Collectors.toList());

        // Lấy ID của bản ghi Favorite cuối cùng để làm nextId cho lần gọi sau
        String nextKeysetId = (favoriteSlice.hasNext() && !dtos.isEmpty())
                ? favoriteSlice.getContent().get(favoriteSlice.getContent().size() - 1).getId()
                : null;

        return new KeysetPageResponse<>(dtos, nextKeysetId, favoriteSlice.hasNext());
    }

    @Override
    public List<EventSelectionDTO> findEventSelectionForAdmin() {
        return eventRepository.findAllByDeletedAtIsNull()
                .stream()
                .map(event -> {
                    EventSelectionDTO eventSelectionDTO = new EventSelectionDTO();
                    eventSelectionDTO.setId(event.getId());
                    eventSelectionDTO.setName(event.getName());
                    return eventSelectionDTO;
                }).collect(Collectors.toList());
    }

    @Override
    public List<EventSelectionDTO> findEventSelectionForMe() {
        String userId = securityUtils.getCurrentUserId();
        User user = Optional.ofNullable(userRepository.findUserById(userId))
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        return eventRepository.findEventsByUser_Id(user.getId())
                .stream()
                .filter(event -> event.getDeletedAt() == null)
                .map(event -> {
                    EventSelectionDTO eventSelectionDTO = new EventSelectionDTO();
                    eventSelectionDTO.setId(event.getId());
                    eventSelectionDTO.setName(event.getName());
                    return eventSelectionDTO;
                }).collect(Collectors.toList());
    }

    private List<String> extractIdsToDelete(List<String> oldIds, List<String> newIds) {
        List<String> idsForDelete = new ArrayList<>();
        Set<String> markedIds = newIds.stream().collect(Collectors.toSet());
        for (String id : oldIds) {
            if (!markedIds.contains(id)) {
                idsForDelete.add(id);
            }
        }
        return idsForDelete;
    }

    @Override
    @Transactional
    public void softDeleteEvent(String id) {
        Event event = eventRepository.findEventById(id);
        if (event == null) {
            throw new AppException(ErrorCode.EVENT_NOT_FOUND);
        }
        if (event.getDeletedAt() != null) {
            log.warn("[EVENT] Sự kiện đã bị xóa trước đó: eventId={}", id);
            throw new AppException(ErrorCode.VALIDATION_ERROR);
        }
        if (event.getStatus() == EventStatus.APPROVED ||
                event.getStatus() == EventStatus.PUBLISHED ||
                event.getStatus() == EventStatus.CANCELLED) {
            log.warn("[EVENT] Không thể xóa sự kiện đã duyệt/xuất bản/hủy: eventId={}, status={}", id,
                    event.getStatus());
            throw new AppException(ErrorCode.CANNOT_DELETE_APPROVED_OR_PUBLISHED_EVENT);
        }

        // Kiểm tra xem event đã có giao dịch reservation nào chưa
        boolean hasReservations = reservationRepository.existsByEventIdAndDeletedAtIsNull(id);
        if (hasReservations) {
            log.warn("[EVENT] Không thể xóa sự kiện vì đã có đơn đặt vé: eventId={}", id);
            throw new AppException(ErrorCode.EVENT_HAS_RESERVATIONS);
        }

        String userId = securityUtils.getCurrentUserId();
        log.info("[EVENT] Xóa mềm sự kiện: id={}, name={}, userId={}", id, event.getName(), userId);

        long currentVersion = event.getVersion() != null ? event.getVersion() : 0L;
        int updated = eventRepository.claimVersion(event.getId(), currentVersion);
        if (updated == 0) {
            log.warn("[EVENT] Xung đột phiên bản khi xóa mềm sự kiện: eventId={}, expectedVersion={}",
                    id, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        event.setVersion(currentVersion + 1L);
        event.setDeletedAt(LocalDateTime.now());
        event.setDeletedBy(userId);
        eventRepository.save(event);
    }

    @Override
    @Transactional
    public void restoreEvent(String id) {
        Event event = eventRepository.findEventById(id);
        if (event == null) {
            throw new AppException(ErrorCode.EVENT_NOT_FOUND);
        }
        if (event.getDeletedAt() == null) {
            log.warn("[EVENT] Không thể khôi phục sự kiện chưa bị xóa: eventId={}", id);
            throw new AppException(ErrorCode.VALIDATION_ERROR);
        }

        String userId = securityUtils.getCurrentUserId();
        log.info("[EVENT] Khôi phục sự kiện: id={}, name={}, userId={}", id, event.getName(), userId);

        long currentVersion = event.getVersion() != null ? event.getVersion() : 0L;
        int updated = eventRepository.claimVersion(event.getId(), currentVersion);
        if (updated == 0) {
            log.warn("[EVENT] Xung đột phiên bản khi khôi phục sự kiện: eventId={}, expectedVersion={}",
                    id, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        event.setVersion(currentVersion + 1L);
        event.setDeletedAt(null);
        event.setDeletedBy(null);
        event.setUpdatedAt(LocalDateTime.now());
        event.setUpdatedBy(userId);
        eventRepository.save(event);
    }

    private boolean hasEventInfoChanged(Event event, UpdateEventReq req,
            List<String> fileIdsForUpdate, List<String> fileIdsForDelete) {
        if (!fileIdsForUpdate.isEmpty() || !fileIdsForDelete.isEmpty()) {
            return true;
        }
        String currentProvinceId = event.getProvince() != null ? event.getProvince().getId() : null;
        String currentCategoryId = event.getCategory() != null ? event.getCategory().getId() : null;
        String currentUserId = event.getUser() != null ? event.getUser().getId() : null;
        String currentBannerId = event.getBanner() != null ? event.getBanner().getId() : null;
        String currentPosterId = event.getPoster() != null ? event.getPoster().getId() : null;
        String currentOrganizerLogoId = event.getOrganizerLogo() != null ? event.getOrganizerLogo().getId() : null;

        return !Objects.equals(event.getName(), req.getName())
                || !Objects.equals(event.getDescriptionHtml(), req.getDescriptionHtml())
                || !Objects.equals(event.getDescriptionText(), req.getDescriptionText())
                || !Objects.equals(event.getLocation(), req.getLocation())
                || !Objects.equals(event.getAddress(), req.getAddress())
                || !Objects.equals(currentProvinceId, req.getProvinceId())
                || !Objects.equals(currentCategoryId, req.getCategoryId())
                || !Objects.equals(currentUserId, req.getUserId())
                || !Objects.equals(currentBannerId, req.getBannerId())
                || !Objects.equals(currentPosterId, req.getPosterId())
                || !Objects.equals(currentOrganizerLogoId, req.getOrganizerLogoId())
                || !Objects.equals(event.getOrganizerName(), req.getOrganizerName())
                || !Objects.equals(event.getOrganizerInfo(), req.getOrganizerInfo());
    }
}