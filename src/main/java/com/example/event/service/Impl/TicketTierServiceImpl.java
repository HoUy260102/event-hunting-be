package com.example.event.service.Impl;

import com.example.event.config.security.SecurityUtils;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.ShowStatus;
import com.example.event.constant.TicketTierStatus;
import com.example.event.dto.TicketTierDTO;
import com.example.event.dto.request.CreateTicketTierReq;
import com.example.event.dto.request.UpdateTicketTierReq;
import com.example.event.entity.Show;
import com.example.event.entity.TicketTier;
import com.example.event.entity.TicketType;
import com.example.event.exception.AppException;
import com.example.event.mapper.TicketTierMapper;
import com.example.event.repository.TicketTierRepository;
import com.example.event.repository.TicketTypeRepository;
import com.example.event.service.TicketTierService;
import com.example.event.validation.TicketTierValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class TicketTierServiceImpl implements TicketTierService {
    private final TicketTierRepository ticketTierRepository;
    private final TicketTypeRepository ticketTypeRepository;
    private final TicketTierMapper ticketTierMapper;
    private final TicketTierValidator ticketTierValidator;
    private final SecurityUtils securityUtils;
    private final ShowSyncHelper showSyncHelper;

    @Override
    public List<TicketTier> createTicketTiers(List<CreateTicketTierReq> ticketTiersReq,
            TicketType ticketType,
            String creatorId) {
        List<TicketTier> ticketTiersToSave = new ArrayList<>();
        for (CreateTicketTierReq ticketTierReq : ticketTiersReq) {
            TicketTier ticketTier = new TicketTier();
            ticketTier.setName(ticketTierReq.getName());
            ticketTier.setPrice(ticketTierReq.getPrice());
            ticketTier.setLimitQuantity(ticketTierReq.getLimitQuantity());
            ticketTier.setSoldQuantity(0);
            ticketTier.setReservedQuantity(0);
            ticketTier.setSaleStartTime(ticketTierReq.getSaleStartTime());
            ticketTier.setSaleEndTime(ticketTierReq.getSaleEndTime());
            ticketTier.setDescription(ticketTierReq.getDescription());
            ticketTier.setStatus(TicketTierStatus.ACTIVE);
            ticketTier.setTicketType(ticketType);

            ticketTier.setCreatedAt(LocalDateTime.now());
            ticketTier.setCreatedBy(creatorId);
            ticketTier.setUpdatedAt(LocalDateTime.now());
            ticketTier.setUpdatedBy(creatorId);
            ticketTiersToSave.add(ticketTier);
        }
        return ticketTiersToSave;
    }

    @Override
    @Transactional
    public TicketTierDTO createTicketTier(String ticketTypeId, CreateTicketTierReq req) {
        TicketType ticketType = Optional.ofNullable(ticketTypeRepository.findTicketTypeById(ticketTypeId))
                .orElseThrow(() -> new AppException(ErrorCode.TICKET_TYPE_NOT_FOUND));
        if (ticketType.getDeletedAt() != null) {
            throw new AppException(ErrorCode.TICKET_TYPE_NOT_FOUND);
        }

        Show show = ticketType.getShow();
        if (show.getStatus() == ShowStatus.CANCELLED) {
            throw new AppException(ErrorCode.SHOW_ALREADY_CANCELLED);
        }

        List<TicketTier> existingTiers = ticketTierRepository
                .findTicketTiersByTicketType_IdAndDeletedAtIsNull(ticketTypeId);
        Map<String, String> errorDetails = ticketTierValidator.validateForCreate(req, show, existingTiers);
        if (!errorDetails.isEmpty()) {
            log.warn("[TICKET-TIER] Xác thực tạo hạng vé thất bại: typeId={}, errors={}", ticketTypeId, errorDetails);
            throw new AppException(ErrorCode.VALIDATION_ERROR, errorDetails);
        }

        String creatorId = securityUtils.getCurrentUserId();
        LocalDateTime now = LocalDateTime.now();

        TicketTier ticketTier = new TicketTier();
        ticketTier.setName(req.getName());
        ticketTier.setPrice(req.getPrice());
        ticketTier.setLimitQuantity(req.getLimitQuantity());
        ticketTier.setSoldQuantity(0);
        ticketTier.setReservedQuantity(0);
        ticketTier.setSaleStartTime(req.getSaleStartTime());
        ticketTier.setSaleEndTime(req.getSaleEndTime());
        ticketTier.setDescription(req.getDescription());
        ticketTier.setStatus(TicketTierStatus.ACTIVE);
        ticketTier.setTicketType(ticketType);
        ticketTier.setCreatedAt(now);
        ticketTier.setCreatedBy(creatorId);
        ticketTier.setUpdatedAt(now);
        ticketTier.setUpdatedBy(creatorId);

        TicketTier savedTier = ticketTierRepository.saveAndFlush(ticketTier);

        if (show.getStatus() == ShowStatus.ACTIVE) {
            showSyncHelper.syncTicketTierStockToRedis(show, ticketType, savedTier);
            showSyncHelper.updateEventScheduleAndMinPrice(show.getEvent());
        }

        log.info("[TICKET-TIER] Tạo hạng vé mới thành công: tierId={}, typeId={}, creatorId={}",
                savedTier.getId(), ticketTypeId, creatorId);
        return ticketTierMapper.toDTO(savedTier);
    }

    @Override
    @Transactional
    public TicketTierDTO updateTicketTier(String tierId, UpdateTicketTierReq req) {
        TicketTier ticketTier = Optional.ofNullable(ticketTierRepository.findTicketTierById(tierId))
                .orElseThrow(() -> new AppException(ErrorCode.TICKET_TIER_NOT_FOUND));
        if (ticketTier.getDeletedAt() != null) {
            throw new AppException(ErrorCode.TICKET_TIER_NOT_FOUND);
        }

        TicketType ticketType = ticketTier.getTicketType();
        Show show = ticketType.getShow();
        if (show.getStatus() == ShowStatus.CANCELLED) {
            throw new AppException(ErrorCode.SHOW_ALREADY_CANCELLED);
        }

        long currentVersion = ticketTier.getVersion() != null ? ticketTier.getVersion() : 0L;
        if (req.getVersion() != null && !Objects.equals(req.getVersion(), currentVersion)) {
            log.warn(
                    "[TICKET-TIER] Xung đột phiên bản khi cập nhật hạng vé: tierId={}, expectedVersion={}, actualVersion={}",
                    tierId, req.getVersion(), currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }

        if (req.getLimitQuantity() < ticketTier.getSoldQuantity()) {
            log.warn(
                    "[TICKET-TIER] Số lượng giới hạn nhỏ hơn số vé đã bán: tierId={}, limitQuantity={}, soldQuantity={}",
                    tierId, req.getLimitQuantity(), ticketTier.getSoldQuantity());
            throw new AppException(ErrorCode.LIMIT_QUANTITY_LESS_THAN_SOLD);
        }

        List<TicketTier> existingTiers = ticketTierRepository
                .findTicketTiersByTicketType_IdAndDeletedAtIsNull(ticketType.getId());
        Map<String, String> errorDetails = ticketTierValidator.validateForUpdate(req, show, ticketTier, existingTiers);
        if (!errorDetails.isEmpty()) {
            log.warn("[TICKET-TIER] Xác thực cập nhật hạng vé thất bại: tierId={}, errors={}", tierId, errorDetails);
            throw new AppException(ErrorCode.VALIDATION_ERROR, errorDetails);
        }

        if (!hasTicketTierChanged(ticketTier, req)) {
            return ticketTierMapper.toDTO(ticketTier);
        }

        long expectedVersion = req.getVersion() != null ? req.getVersion() : currentVersion;
        int updated = ticketTierRepository.claimVersion(tierId, expectedVersion);
        if (updated == 0) {
            log.warn(
                    "[TICKET-TIER] Xung đột phiên bản khi cập nhật hạng vé: tierId={}, expectedVersion={}, actualVersion={}",
                    tierId, expectedVersion, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }

        String updatorId = securityUtils.getCurrentUserId();
        boolean priceOrStatusChanged = !Objects.equals(ticketTier.getPrice(), req.getPrice())
                || (req.getStatus() != null && !Objects.equals(ticketTier.getStatus(), req.getStatus()));
        boolean limitChanged = !Objects.equals(ticketTier.getLimitQuantity(), req.getLimitQuantity());

        ticketTier.setVersion(expectedVersion + 1L);
        ticketTier.setName(req.getName());
        ticketTier.setPrice(req.getPrice());
        ticketTier.setLimitQuantity(req.getLimitQuantity());
        ticketTier.setSaleStartTime(req.getSaleStartTime());
        ticketTier.setSaleEndTime(req.getSaleEndTime());
        ticketTier.setDescription(req.getDescription());
        if (req.getStatus() != null) {
            ticketTier.setStatus(req.getStatus());
        }
        ticketTier.setUpdatedAt(LocalDateTime.now());
        ticketTier.setUpdatedBy(updatorId);

        TicketTier savedTier = ticketTierRepository.saveAndFlush(ticketTier);

        if (show.getStatus() == ShowStatus.ACTIVE) {
            if (limitChanged) {
                showSyncHelper.syncTicketTierStockToRedis(show, ticketType, savedTier);
            }
            if (priceOrStatusChanged) {
                showSyncHelper.updateEventScheduleAndMinPrice(show.getEvent());
            }
        }

        log.info("[TICKET-TIER] Cập nhật hạng vé thành công: tierId={}, version={}, updatorId={}",
                savedTier.getId(), savedTier.getVersion(), updatorId);
        return ticketTierMapper.toDTO(savedTier);
    }

    @Override
    @Transactional
    public void deleteTicketTier(String tierId) {
        TicketTier ticketTier = Optional.ofNullable(ticketTierRepository.findTicketTierById(tierId))
                .orElseThrow(() -> new AppException(ErrorCode.TICKET_TIER_NOT_FOUND));
        if (ticketTier.getDeletedAt() != null) {
            throw new AppException(ErrorCode.TICKET_TIER_NOT_FOUND);
        }

        TicketType ticketType = ticketTier.getTicketType();
        Show show = ticketType.getShow();
        if (show.getStatus() == ShowStatus.CANCELLED) {
            throw new AppException(ErrorCode.SHOW_ALREADY_CANCELLED);
        }
        if (ticketTier.getSoldQuantity() > 0) {
            throw new AppException(ErrorCode.LIMIT_QUANTITY_LESS_THAN_SOLD);
        }

        List<TicketTier> existingTiers = ticketTierRepository
                .findTicketTiersByTicketType_IdAndDeletedAtIsNull(ticketType.getId());
        if (existingTiers.size() <= 1) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Phải có ít nhất một đợt mở bán (Tier)");
        }

        String deletorId = securityUtils.getCurrentUserId();
        ticketTierRepository.softDeleteTiersByIds(List.of(tierId), LocalDateTime.now(), deletorId);

        if (show.getStatus() == ShowStatus.ACTIVE) {
            showSyncHelper.updateEventScheduleAndMinPrice(show.getEvent());
        }
        log.info("[TICKET-TIER] Xóa mềm hạng vé thành công: tierId={}, deletorId={}", tierId, deletorId);
    }

    @Transactional
    public void softDeleteTicketTiers(List<String> tierIds, String deletorId) {
        if (tierIds == null || tierIds.isEmpty())
            return;

        LocalDateTime now = LocalDateTime.now();

        List<TicketTier> tiers = ticketTierRepository.findAllById(tierIds);
        for (TicketTier tier : tiers) {
            if (tier.getSoldQuantity() > 0) {
                throw new AppException(ErrorCode.LIMIT_QUANTITY_LESS_THAN_SOLD);
            }
        }

        ticketTierRepository.softDeleteTiersByIds(tierIds, now, deletorId);
    }

    private boolean hasTicketTierChanged(TicketTier ticketTier, UpdateTicketTierReq req) {
        boolean statusChanged = req.getStatus() != null && !Objects.equals(ticketTier.getStatus(), req.getStatus());
        return statusChanged
                || !Objects.equals(ticketTier.getName(), req.getName())
                || !Objects.equals(ticketTier.getPrice(), req.getPrice())
                || !Objects.equals(ticketTier.getLimitQuantity(), req.getLimitQuantity())
                || !Objects.equals(ticketTier.getSaleStartTime(), req.getSaleStartTime())
                || !Objects.equals(ticketTier.getSaleEndTime(), req.getSaleEndTime())
                || !Objects.equals(ticketTier.getDescription(), req.getDescription());
    }
}
