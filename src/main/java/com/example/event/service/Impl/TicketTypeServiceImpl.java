package com.example.event.service.Impl;

import com.example.event.config.security.SecurityUtils;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.SeatMapType;
import com.example.event.constant.SeatingType;
import com.example.event.constant.ShowStatus;
import com.example.event.constant.TicketTypeStatus;
import com.example.event.dto.SeatDTO;
import com.example.event.dto.TicketTypeDTO;
import com.example.event.dto.TicketTypeSelectionDTO;
import com.example.event.dto.request.CreateTicketTypeReq;
import com.example.event.dto.request.UpdateSeatReq;
import com.example.event.dto.request.UpdateTicketTypeReq;
import com.example.event.entity.Seat;
import com.example.event.entity.Show;
import com.example.event.entity.TicketTier;
import com.example.event.entity.TicketType;
import com.example.event.exception.AppException;
import com.example.event.mapper.SeatMapper;
import com.example.event.mapper.TicketTypeMapper;
import com.example.event.repository.SeatRepository;
import com.example.event.repository.ShowRepository;
import com.example.event.repository.TicketTierRepository;
import com.example.event.repository.TicketTypeRepository;
import com.example.event.service.SeatService;
import com.example.event.service.TicketTierService;
import com.example.event.service.TicketTypeService;
import com.example.event.validation.TicketTypeValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class TicketTypeServiceImpl implements TicketTypeService {
    private final TicketTypeRepository ticketTypeRepository;
    private final TicketTierRepository ticketTierRepository;
    private final ShowRepository showRepository;
    private final SeatRepository seatRepository;
    private final SeatMapper seatMapper;
    private final TicketTypeMapper ticketTypeMapper;
    private final TicketTierService ticketTierService;
    private final SeatService seatService;
    private final TicketTypeValidator ticketTypeValidator;
    private final SecurityUtils securityUtils;
    private final ShowSyncHelper showSyncHelper;

    @Override
    public List<TicketType> createTicketTypes(List<CreateTicketTypeReq> ticketTypesReq,
            Show show,
            String creatorId) {
        List<TicketType> ticketTypesToSave = new ArrayList<>();
        for (CreateTicketTypeReq ticketTypeReq : ticketTypesReq) {
            TicketType ticketType = new TicketType();
            ticketType.setName(ticketTypeReq.getName());
            ticketType.setTotalQuantity(ticketTypeReq.getTotalQuantity());
            ticketType.setReservedQuantity(0);
            ticketType.setSoldQuantity(0);
            ticketType.setStatus(TicketTypeStatus.ACTIVE);
            ticketType.setSeatMapSvg(ticketTypeReq.getSeatMapSvg());
            ticketType.setSeatingType(ticketTypeReq.getSeatingType());
            ticketType.setSectionId(ticketTypeReq.getSectionId());
            ticketType.setShow(show);

            ticketType.setCreatedAt(LocalDateTime.now());
            ticketType.setCreatedBy(creatorId);
            ticketType.setUpdatedAt(LocalDateTime.now());
            ticketType.setUpdatedBy(creatorId);
            ticketTypesToSave.add(ticketType);
        }
        return ticketTypesToSave;
    }

    @Override
    @Transactional
    public TicketTypeDTO createTicketType(String showId, CreateTicketTypeReq req) {
        Show show = Optional.ofNullable(showRepository.findShowById(showId))
                .orElseThrow(() -> new AppException(ErrorCode.SHOW_NOT_FOUND));
        if (show.getDeletedAt() != null) {
            throw new AppException(ErrorCode.SHOW_NOT_FOUND);
        }
        if (show.getStatus() == ShowStatus.CANCELLED) {
            throw new AppException(ErrorCode.SHOW_ALREADY_CANCELLED);
        }

        List<TicketType> existingTypes = ticketTypeRepository.findTicketTypesByShow_IdAndDeletedAtIsNull(showId);
        Map<String, String> errorDetails = ticketTypeValidator.validateForCreate(req, show, existingTypes);
        if (!errorDetails.isEmpty()) {
            log.warn("[TICKET-TYPE] Xác thực tạo loại vé thất bại: showId={}, errors={}", showId, errorDetails);
            throw new AppException(ErrorCode.VALIDATION_ERROR, errorDetails);
        }

        String creatorId = securityUtils.getCurrentUserId();
        LocalDateTime now = LocalDateTime.now();

        TicketType ticketType = new TicketType();
        ticketType.setName(req.getName());
        ticketType.setTotalQuantity(req.getTotalQuantity());
        ticketType.setReservedQuantity(0);
        ticketType.setSoldQuantity(0);
        ticketType.setStatus(TicketTypeStatus.ACTIVE);
        ticketType.setSeatMapSvg(req.getSeatMapSvg());
        ticketType.setSeatingType(req.getSeatingType());
        ticketType.setSectionId(req.getSectionId());
        ticketType.setShow(show);
        ticketType.setCreatedAt(now);
        ticketType.setCreatedBy(creatorId);
        ticketType.setUpdatedAt(now);
        ticketType.setUpdatedBy(creatorId);

        TicketType savedType = ticketTypeRepository.saveAndFlush(ticketType);

        List<TicketTier> tiers = ticketTierService.createTicketTiers(req.getTicketTiers(), savedType, creatorId);
        ticketTierRepository.saveAllAndFlush(tiers);

        List<Seat> seats;
        if (show.getSeatMapType() == SeatMapType.SECTION_WITH_SEATS
                && savedType.getSeatingType() == SeatingType.SEATED) {
            seats = seatService.createSeats(req.getSeats(), savedType, creatorId);
        } else {
            seats = seatService.createUnassignedSeats(savedType, creatorId);
        }
        seatRepository.saveAll(seats);

        savedType.setTicketTiers(tiers);
        savedType.setSeats(seats);

        if (show.getStatus() == ShowStatus.ACTIVE) {
            showSyncHelper.syncTicketTypeStockToRedis(show, savedType);
            showSyncHelper.updateEventScheduleAndMinPrice(show.getEvent());
        }

        log.info("[TICKET-TYPE] Tạo loại vé mới thành công: typeId={}, showId={}, creatorId={}",
                savedType.getId(), showId, creatorId);
        return ticketTypeMapper.toDTO(savedType);
    }

    @Override
    @Transactional
    public TicketTypeDTO updateTicketType(String ticketTypeId, UpdateTicketTypeReq req) {
        TicketType ticketType = Optional.ofNullable(ticketTypeRepository.findTicketTypeById(ticketTypeId))
                .orElseThrow(() -> new AppException(ErrorCode.TICKET_TYPE_NOT_FOUND));
        if (ticketType.getDeletedAt() != null) {
            throw new AppException(ErrorCode.TICKET_TYPE_NOT_FOUND);
        }

        Show show = ticketType.getShow();
        if (show.getStatus() == ShowStatus.CANCELLED) {
            throw new AppException(ErrorCode.SHOW_ALREADY_CANCELLED);
        }

        long currentVersion = ticketType.getVersion() != null ? ticketType.getVersion() : 0L;
        if (req.getVersion() != null && !Objects.equals(req.getVersion(), currentVersion)) {
            log.warn(
                    "[TICKET-TYPE] Xung đột phiên bản khi cập nhật loại vé: typeId={}, expectedVersion={}, actualVersion={}",
                    ticketTypeId, req.getVersion(), currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }

        if (req.getTotalQuantity() < ticketType.getReservedQuantity()) {
            log.warn(
                    "[TICKET-TYPE] Tổng số lượng vé nhỏ hơn số lượng đã đặt trước: typeId={}, totalQuantity={}, reservedQuantity={}",
                    ticketTypeId, req.getTotalQuantity(), ticketType.getReservedQuantity());
            throw new AppException(ErrorCode.TOTAL_QUANTITY_LESS_THAN_SOLD);
        }
        if (show.getStatus() != ShowStatus.DRAFT
                && !Objects.equals(ticketType.getSeatingType(), req.getSeatingType())) {
            log.warn(
                    "[TICKET-TYPE] Không được phép đổi kiểu ghế khi suất diễn không ở trạng thái DRAFT: typeId={}, showStatus={}",
                    ticketTypeId, show.getStatus());
            throw new AppException(ErrorCode.SEATING_TYPE_UPDATE_FORBIDDEN);
        }

        List<TicketType> existingTypes = ticketTypeRepository.findTicketTypesByShow_IdAndDeletedAtIsNull(show.getId());
        Map<String, String> errorDetails = ticketTypeValidator.validateForUpdate(req, show, ticketType, existingTypes);
        if (!errorDetails.isEmpty()) {
            log.warn("[TICKET-TYPE] Xác thực cập nhật loại vé thất bại: typeId={}, errors={}", ticketTypeId,
                    errorDetails);
            throw new AppException(ErrorCode.VALIDATION_ERROR, errorDetails);
        }

        boolean isAssignedSeated = show.getSeatMapType() == SeatMapType.SECTION_WITH_SEATS
                && req.getSeatingType() == SeatingType.SEATED;
        boolean quantityChanged = !Objects.equals(ticketType.getTotalQuantity(), req.getTotalQuantity());
        boolean seatsChanged = isAssignedSeated && haveAssignedSeatsChanged(ticketType, req.getSeats());

        if (!hasTicketTypeChanged(ticketType, req) && !seatsChanged) {
            return ticketTypeMapper.toDTO(ticketType);
        }

        long expectedVersion = req.getVersion() != null ? req.getVersion() : currentVersion;
        int updated = ticketTypeRepository.claimVersion(ticketTypeId, expectedVersion);
        if (updated == 0) {
            log.warn(
                    "[TICKET-TYPE] Xung đột phiên bản khi cập nhật loại vé: typeId={}, expectedVersion={}, actualVersion={}",
                    ticketTypeId, expectedVersion, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }

        String updatorId = securityUtils.getCurrentUserId();
        ticketType.setVersion(expectedVersion + 1L);
        ticketType.setName(req.getName());
        ticketType.setTotalQuantity(req.getTotalQuantity());
        ticketType.setSeatingType(req.getSeatingType());
        ticketType.setSectionId(req.getSectionId());
        ticketType.setSeatMapSvg(req.getSeatMapSvg());
        ticketType.setUpdatedAt(LocalDateTime.now());
        ticketType.setUpdatedBy(updatorId);

        TicketType savedType = ticketTypeRepository.saveAndFlush(ticketType);

        if (isAssignedSeated && seatsChanged) {
            List<Seat> updatedSeats = seatService.updateAssignedSeats(req.getSeats(), savedType, updatorId);
            seatRepository.saveAll(updatedSeats);
            savedType.setSeats(updatedSeats);
        } else if (!isAssignedSeated && quantityChanged) {
            List<Seat> updatedSeats = seatService.updateUnassignedSeats(savedType, req.getTotalQuantity(), updatorId);
            seatRepository.saveAll(updatedSeats);
            savedType.setSeats(updatedSeats);
        }

        if (show.getStatus() == ShowStatus.ACTIVE && quantityChanged && !isAssignedSeated) {
            showSyncHelper.syncTicketTypeStockToRedis(show, savedType);
        }

        log.info("[TICKET-TYPE] Cập nhật loại vé thành công: typeId={}, version={}, updatorId={}",
                savedType.getId(), savedType.getVersion(), updatorId);
        return ticketTypeMapper.toDTO(savedType);
    }

    @Override
    @Transactional
    public void deleteTicketType(String ticketTypeId) {
        TicketType ticketType = Optional.ofNullable(ticketTypeRepository.findTicketTypeById(ticketTypeId))
                .orElseThrow(() -> new AppException(ErrorCode.TICKET_TYPE_NOT_FOUND));
        if (ticketType.getDeletedAt() != null) {
            throw new AppException(ErrorCode.TICKET_TYPE_NOT_FOUND);
        }
        Show show = ticketType.getShow();
        if (show.getStatus() == ShowStatus.CANCELLED) {
            throw new AppException(ErrorCode.SHOW_ALREADY_CANCELLED);
        }
        if (ticketType.getReservedQuantity() > 0) {
            throw new AppException(ErrorCode.TOTAL_QUANTITY_LESS_THAN_SOLD);
        }

        String deletorId = securityUtils.getCurrentUserId();
        LocalDateTime now = LocalDateTime.now();
        List<String> typeIds = List.of(ticketTypeId);
        ticketTierRepository.softDeleteTiersByTypeIds(typeIds, now, deletorId);
        seatRepository.softDeleteSeatsByTicketTypeIds(typeIds, now, deletorId);
        ticketTypeRepository.softDeleteTypesByIds(typeIds, now, deletorId);

        if (show.getStatus() == ShowStatus.ACTIVE) {
            showSyncHelper.updateEventScheduleAndMinPrice(show.getEvent());
        }
        log.info("[TICKET-TYPE] Xóa mềm loại vé thành công: typeId={}, deletorId={}", ticketTypeId, deletorId);
    }

    @Override
    public List<TicketTypeSelectionDTO> findTicketTypeSelectionByShowId(String showId) {
        Show show = Optional.ofNullable(showRepository.findShowById(showId))
                .orElseThrow(() -> new AppException(ErrorCode.SHOW_NOT_FOUND));
        return ticketTypeRepository.findTicketTypesByShow_Id(show.getId())
                .stream()
                .map(ticketType -> {
                    TicketTypeSelectionDTO ticketTypeSelectionDTO = new TicketTypeSelectionDTO();
                    ticketTypeSelectionDTO.setId(ticketType.getId());
                    ticketTypeSelectionDTO.setName(ticketType.getName());
                    return ticketTypeSelectionDTO;
                }).collect(Collectors.toList());
    }

    @Transactional
    public void softDeleteTicketTypes(List<String> typeIds, String deletorId) {
        if (typeIds == null || typeIds.isEmpty())
            return;

        LocalDateTime now = LocalDateTime.now();

        List<TicketType> types = ticketTypeRepository.findAllById(typeIds);
        for (TicketType type : types) {
            if (type.getReservedQuantity() > 0) {
                log.warn("[TICKET-TYPE] Không thể xóa loại vé vì đã có vé được giữ chỗ: typeId={}, reservedQuantity={}",
                        type.getId(), type.getReservedQuantity());
                throw new AppException(ErrorCode.TOTAL_QUANTITY_LESS_THAN_SOLD);
            }
        }

        ticketTierRepository.softDeleteTiersByTypeIds(typeIds, now, deletorId);
        seatRepository.softDeleteSeatsByTicketTypeIds(typeIds, now, deletorId);
        ticketTypeRepository.softDeleteTypesByIds(typeIds, now, deletorId);
        log.info("[TICKET-TYPE] Xóa mềm {} loại vé thành công: deletorId={}", typeIds.size(), deletorId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SeatDTO> findSeatsByTicketTypeId(String ticketTypeId) {
        return seatRepository.findSeatsByTicketType_IdAndDeletedAtIsNull(ticketTypeId)
                .stream()
                .map(seatMapper::toDTO)
                .collect(Collectors.toList());
    }

    private boolean hasTicketTypeChanged(TicketType ticketType, UpdateTicketTypeReq req) {
        return !Objects.equals(ticketType.getName(), req.getName())
                || !Objects.equals(ticketType.getTotalQuantity(), req.getTotalQuantity())
                || !Objects.equals(ticketType.getSeatingType(), req.getSeatingType())
                || !Objects.equals(ticketType.getSectionId(), req.getSectionId())
                || !Objects.equals(ticketType.getSeatMapSvg(), req.getSeatMapSvg());
    }

    private boolean haveAssignedSeatsChanged(TicketType ticketType, List<UpdateSeatReq> reqSeats) {
        if (reqSeats == null) {
            return false;
        }
        List<Seat> existingSeats = seatRepository.findSeatsByTicketType_IdAndDeletedAtIsNull(ticketType.getId());
        Set<String> existingCodes = existingSeats.stream().map(Seat::getSeatCode).collect(Collectors.toSet());
        Set<String> requestCodes = reqSeats.stream().map(UpdateSeatReq::getSeatCode).collect(Collectors.toSet());
        return !Objects.equals(existingCodes, requestCodes);
    }
}
