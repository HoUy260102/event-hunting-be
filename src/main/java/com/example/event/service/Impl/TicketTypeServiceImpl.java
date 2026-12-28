package com.example.event.service.Impl;

import com.example.event.constant.ErrorCode;
import com.example.event.constant.ShowStatus;
import com.example.event.constant.TicketTypeStatus;
import com.example.event.dto.SeatDTO;
import com.example.event.dto.TicketTypeSelectionDTO;
import com.example.event.dto.request.CreateTicketTypeReq;
import com.example.event.dto.request.UpdateTicketTypeReq;
import com.example.event.entity.Show;
import com.example.event.entity.TicketType;
import com.example.event.exception.AppException;
import com.example.event.mapper.SeatMapper;
import com.example.event.repository.SeatRepository;
import com.example.event.repository.ShowRepository;
import com.example.event.repository.TicketTierRepository;
import com.example.event.repository.TicketTypeRepository;
import com.example.event.service.TicketTypeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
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
            ticketType.setReservedQuantity(0);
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
    public List<TicketType> updateTicketTypes(List<UpdateTicketTypeReq> ticketTypesReq, Show show, String updatorId) {
        List<TicketType> existingTypes = ticketTypeRepository.findTicketTypesByShow_IdAndDeletedAtIsNull(show.getId());

        // 2. Xác định những ID bị xóa
        List<String> newTicketTypeIds = ticketTypesReq.stream()
                .map(UpdateTicketTypeReq::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        List<String> deletedTypeIds = existingTypes.stream()
                .map(TicketType::getId)
                .filter(id -> !newTicketTypeIds.contains(id))
                .collect(Collectors.toList());

        if (!deletedTypeIds.isEmpty()) {
            log.info("[TICKET-TYPE] Xóa mềm {} loại vé không còn trong danh sách | showId={}", deletedTypeIds.size(), show.getId());
            softDeleteTicketTypes(deletedTypeIds, updatorId);
        }

        List<TicketType> ticketTypesToSave = new ArrayList<>();
        for (UpdateTicketTypeReq ticketTypeReq : ticketTypesReq) {
            if (ticketTypeReq.getId() == null) {
                TicketType ticketType = new TicketType();
                ticketType.setName(ticketTypeReq.getName());
                ticketType.setTotalQuantity(ticketTypeReq.getTotalQuantity());
                ticketType.setSoldQuantity(0);
                ticketType.setReservedQuantity(0);
                ticketType.setStatus(TicketTypeStatus.ACTIVE);
                ticketType.setSeatingType(ticketTypeReq.getSeatingType());
                ticketType.setSeatMapSvg(ticketTypeReq.getSeatMapSvg());
                ticketType.setSectionId(ticketTypeReq.getSectionId());
                ticketType.setShow(show);

                ticketType.setCreatedAt(LocalDateTime.now());
                ticketType.setCreatedBy(updatorId);
                ticketType.setUpdatedAt(LocalDateTime.now());
                ticketType.setUpdatedBy(updatorId);
                ticketTypesToSave.add(ticketType);
            }else {
                TicketType ticketType = Optional.ofNullable(ticketTypeRepository.findTicketTypeById(ticketTypeReq.getId()))
                        .orElseThrow(() -> new AppException(ErrorCode.TICKET_TYPE_NOT_FOUND));

                long currentVersion = ticketType.getVersion() != null ? ticketType.getVersion() : 0L;
                if (ticketTypeReq.getVersion() != null && !Objects.equals(ticketTypeReq.getVersion(), currentVersion)) {
                    log.warn("[TICKET-TYPE] Xung đột phiên bản khi cập nhật loại vé: typeId={}, expectedVersion={}, actualVersion={}",
                            ticketType.getId(), ticketTypeReq.getVersion(), currentVersion);
                    throw new AppException(ErrorCode.CONCURRENT_UPDATE);
                }

                if (ticketTypeReq.getTotalQuantity() < ticketType.getReservedQuantity()) {
                    log.warn("[TICKET-TYPE] Tổng số lượng vé nhỏ hơn số lượng đã đặt trước: typeId={}, totalQuantity={}, reservedQuantity={}",
                            ticketType.getId(), ticketTypeReq.getTotalQuantity(), ticketType.getReservedQuantity());
                    throw new AppException(ErrorCode.TOTAL_QUANTITY_LESS_THAN_SOLD);
                }
                if (show.getStatus() != ShowStatus.DRAFT && !ticketType.getSeatingType().equals(ticketTypeReq.getSeatingType())) {
                    log.warn("[TICKET-TYPE] Không được phép đổi kiểu ghế khi suất diễn không ở trạng thái DRAFT: typeId={}, showStatus={}",
                            ticketType.getId(), show.getStatus());
                    throw new AppException(ErrorCode.SEATING_TYPE_UPDATE_FORBIDDEN);
                }

                if (hasTicketTypeChanged(ticketType, ticketTypeReq)) {
                    long expectedVersion = ticketTypeReq.getVersion() != null ? ticketTypeReq.getVersion() : currentVersion;
                    int updated = ticketTypeRepository.claimVersion(ticketType.getId(), expectedVersion);
                    if (updated == 0) {
                        log.warn("[TICKET-TYPE] Xung đột phiên bản khi cập nhật loại vé: typeId={}, expectedVersion={}, actualVersion={}",
                                ticketType.getId(), expectedVersion, currentVersion);
                        throw new AppException(ErrorCode.CONCURRENT_UPDATE);
                    }
                    ticketType.setVersion(expectedVersion + 1L);
                    ticketType.setName(ticketTypeReq.getName());
                    ticketType.setTotalQuantity(ticketTypeReq.getTotalQuantity());
                    ticketType.setSeatingType(ticketTypeReq.getSeatingType());
                    ticketType.setSectionId(ticketTypeReq.getSectionId());
                    ticketType.setSeatMapSvg(ticketTypeReq.getSeatMapSvg());
                    ticketType.setShow(show);

                    ticketType.setUpdatedAt(LocalDateTime.now());
                    ticketType.setUpdatedBy(updatorId);
                }
                ticketTypesToSave.add(ticketType);
            }
        }
        return ticketTypesToSave;
    }

    private boolean hasTicketTypeChanged(TicketType ticketType, UpdateTicketTypeReq req) {
        return !Objects.equals(ticketType.getName(), req.getName())
                || !Objects.equals(ticketType.getTotalQuantity(), req.getTotalQuantity())
                || !Objects.equals(ticketType.getSeatingType(), req.getSeatingType())
                || !Objects.equals(ticketType.getSectionId(), req.getSectionId())
                || !Objects.equals(ticketType.getSeatMapSvg(), req.getSeatMapSvg());
    }

    @Override
    public List<TicketTypeSelectionDTO> findTicketTypeSelectionByShowId(String showId) {
        Show show = Optional.ofNullable(showRepository.findShowById(showId))
                .orElseThrow(() -> new AppException(ErrorCode.SHOW_NOT_FOUND));
        List<TicketTypeSelectionDTO> ticketTypeSelectionDTOS = ticketTypeRepository.findTicketTypesByShow_Id(show.getId())
                .stream()
                .map(ticketType -> {
                    TicketTypeSelectionDTO ticketTypeSelectionDTO = new TicketTypeSelectionDTO();
                    ticketTypeSelectionDTO.setId(ticketType.getId());
                    ticketTypeSelectionDTO.setName(ticketType.getName());
                    return ticketTypeSelectionDTO;
                }).collect(Collectors.toList());
        return ticketTypeSelectionDTOS;
    }

    @Transactional
    public void softDeleteTicketTypes(List<String> typeIds, String deletorId) {
        if (typeIds == null || typeIds.isEmpty()) return;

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
}
