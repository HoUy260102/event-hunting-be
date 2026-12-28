package com.example.event.service.Impl;

import com.example.event.config.security.SecurityUtils;
import com.example.event.constant.DiscountType;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.VoucherScope;
import com.example.event.constant.VoucherStatus;
import com.example.event.dto.VoucherDTO;
import com.example.event.dto.request.CreateVoucherReq;
import com.example.event.dto.request.SearchVoucherReq;
import com.example.event.dto.request.UpdateVoucherReq;
import com.example.event.entity.Reservation;
import com.example.event.entity.Show;
import com.example.event.entity.TicketType;
import com.example.event.entity.Voucher;
import com.example.event.exception.AppException;
import com.example.event.mapper.VoucherMapper;
import com.example.event.repository.ShowRepository;
import com.example.event.repository.ReservationRepository;
import com.example.event.repository.TicketTypeRepository;
import com.example.event.repository.VoucherRepository;
import com.example.event.service.VoucherService;
import com.example.event.specification.VoucherSpecifiation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class VoucherServiceImpl implements VoucherService {
    private final VoucherRepository voucherRepository;
    private final ShowRepository showRepository;
    private final VoucherMapper voucherMapper;
    private final TicketTypeRepository ticketTypeRepository;
    private final ReservationRepository reservationRepository;
    private final SecurityUtils securityUtils;

    @Override
    @Transactional
    public VoucherDTO createVoucher(CreateVoucherReq req) {
        String userId = securityUtils.getCurrentUserId();
        log.info("[CREATE VOUCHER] Request: code={}, scope={}, discountType={}",
                req.getCode(), req.getScope(), req.getDiscountType());

        // validate business
        Map<String, String> errors = validateCreate(req);

        // check duplicate code
        if (req.getCode() != null && voucherRepository.existsVoucherByCode(req.getCode().trim().toUpperCase())) {
            log.warn("[CREATE VOUCHER] Trùng code: {}", req.getCode());
            errors.put("code", "Mã voucher đã tồn tại trên hệ thống, vui lòng dùng mã khác");
        }

        if (!errors.isEmpty()) {
            log.warn("[CREATE VOUCHER] Validation failed: {}", errors);
            throw new AppException(ErrorCode.VOUCHER_VALIDATION_ERROR, errors);
        }

        // mapping entity
        Voucher voucher = new Voucher();
        voucher.setName(req.getName().trim());
        voucher.setCode(req.getCode().trim().toUpperCase());
        voucher.setQuantity(req.getQuantity());
        voucher.setStartTime(req.getStartTime());
        voucher.setEndTime(req.getEndTime());
        voucher.setDiscountValue(req.getDiscountValue());
        voucher.setDiscountType(req.getDiscountType());
        voucher.setMinOrderValue(req.getMinOrderValue());
        voucher.setMaxDiscountValue(req.getMaxDiscountValue());
        voucher.setScope(req.getScope());
        voucher.setStatus(VoucherStatus.DRAFT);

        // xử lý theo scope
        if (req.getScope() == VoucherScope.ORGANIZER) {

            Show show = showRepository.findById(req.getShowId())
                    .orElseThrow(() -> {
                        log.warn("[CREATE VOUCHER] Không tìm thấy suất diễn: {}", req.getShowId());
                        return new AppException(ErrorCode.SHOW_NOT_FOUND);
                    });

            voucher.setShow(show);

            List<TicketType> tickets = ticketTypeRepository.findAllById(req.getTicketTypeIds());

            if (tickets.size() != req.getTicketTypeIds().size()) {
                log.warn("[CREATE VOUCHER] Một số loại vé không tồn tại: {}", req.getTicketTypeIds());
                throw new AppException(ErrorCode.TICKET_TYPE_NOT_FOUND);
            }
            voucher.setTicketTypes(tickets);
        } else {
            voucher.setShow(null);
            voucher.setTicketTypes(Collections.emptyList());
        }

        // audit
        voucher.setCreatedAt(LocalDateTime.now());
        voucher.setCreatedBy(userId);
        voucher.setUpdatedAt(LocalDateTime.now());
        voucher.setUpdatedBy(userId);

        // save
        voucherRepository.save(voucher);

        // log success
        log.info("[CREATE VOUCHER] Success: id={}, code={}", voucher.getId(), voucher.getCode());
        return voucherMapper.toDTO(voucher);
    }

    @Override
    @Transactional
    public VoucherDTO updateVoucher(String id, UpdateVoucherReq req) {
        Voucher voucher = Optional.ofNullable(voucherRepository.findVoucherById(id))
                .orElseThrow(() -> new AppException(ErrorCode.VOUCHER_NOT_FOUND));

        String userId = securityUtils.getCurrentUserId();
        log.info("[UPDATE VOUCHER] Request: id={}, code={}, scope={}, discountType={}",
                voucher.getId(), voucher.getCode(), voucher.getScope(), voucher.getDiscountType());

        long currentVersion = voucher.getVersion() != null ? voucher.getVersion() : 0L;
        if (req.getVersion() != null && !Objects.equals(req.getVersion(), currentVersion)) {
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }

        // validate business
        Map<String, String> errors = validateUpdate(req, voucher);

        // Kiểm tra code có tồn tại không
        if (req.getCode() != null && voucherRepository.existsByCodeAndIdNot(req.getCode().trim().toUpperCase(), id)) {
            log.warn("[UPDATE VOUCHER] Phát hiện mã voucher trùng lặp: code={}, id={}",
                    req.getCode(), id);
            errors.put("code", "Mã voucher đã tồn tại trên hệ thống, vui lòng dùng mã khác");
        }

        if (!errors.isEmpty()) {
            log.warn("[UPDATE VOUCHER] Kiểm tra dữ liệu cập nhật thất bại: {}", errors);
            throw new AppException(ErrorCode.VOUCHER_VALIDATION_ERROR, errors);
        }

        List<TicketType> tickets;
        if (voucher.getScope() == VoucherScope.ORGANIZER) {
            tickets = ticketTypeRepository.findAllById(req.getTicketTypeIds());
            if (tickets.size() != req.getTicketTypeIds().size()) {
                log.warn("[UPDATE VOUCHER] Một số loại vé không tồn tại: {}", req.getTicketTypeIds());
                throw new AppException(ErrorCode.TICKET_TYPE_NOT_FOUND);
            }
        } else {
            tickets = Collections.emptyList();
        }

        Long targetMaxDiscountValue = req.getDiscountType() == DiscountType.VALUE
                ? null
                : req.getMaxDiscountValue();

        if (!hasVoucherChanged(voucher, req, targetMaxDiscountValue, tickets)) {
            log.info("[UPDATE VOUCHER] Không có thay đổi nào: id={}, version={}", voucher.getId(), currentVersion);
            return voucherMapper.toDTO(voucher);
        }

        long expectedVersion = req.getVersion() != null ? req.getVersion() : currentVersion;
        int updated = voucherRepository.claimVersion(voucher.getId(), expectedVersion);
        if (updated == 0) {
            log.warn(
                    "[UPDATE VOUCHER] Xung đột phiên bản khi cập nhật voucher: id={}, expectedVersion={}, actualVersion={}",
                    voucher.getId(), expectedVersion, currentVersion);
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }

        // Update voucher
        voucher.setVersion(expectedVersion + 1L);
        voucher.setName(req.getName().trim());
        voucher.setCode(req.getCode().trim().toUpperCase());
        voucher.setQuantity(req.getQuantity());
        voucher.setStartTime(req.getStartTime());
        voucher.setEndTime(req.getEndTime());
        voucher.setDiscountValue(req.getDiscountValue());
        voucher.setMinOrderValue(req.getMinOrderValue());
        voucher.setDiscountType(req.getDiscountType());
        voucher.setStatus(req.getStatus());
        voucher.setMaxDiscountValue(targetMaxDiscountValue);
        voucher.setTicketTypes(tickets);

        voucher.setUpdatedAt(LocalDateTime.now());
        voucher.setUpdatedBy(userId);

        voucherRepository.save(voucher);

        log.info("[UPDATE VOUCHER] Success: id={}, newCode={}",
                voucher.getId(), voucher.getCode());

        return voucherMapper.toDTO(voucher);
    }

    private boolean hasVoucherChanged(Voucher voucher, UpdateVoucherReq req,
            Long targetMaxDiscountValue, List<TicketType> targetTickets) {
        Set<String> currentTicketTypeIds = voucher.getTicketTypes() == null
                ? Collections.emptySet()
                : voucher.getTicketTypes().stream().map(TicketType::getId).collect(Collectors.toSet());
        Set<String> targetTicketTypeIds = targetTickets.stream()
                .map(TicketType::getId)
                .collect(Collectors.toSet());

        return !Objects.equals(voucher.getName(), req.getName().trim())
                || !Objects.equals(voucher.getCode(), req.getCode().trim().toUpperCase())
                || !Objects.equals(voucher.getQuantity(), req.getQuantity())
                || !Objects.equals(voucher.getStartTime(), req.getStartTime())
                || !Objects.equals(voucher.getEndTime(), req.getEndTime())
                || !Objects.equals(voucher.getDiscountValue(), req.getDiscountValue())
                || !Objects.equals(voucher.getMinOrderValue(), req.getMinOrderValue())
                || !Objects.equals(voucher.getDiscountType(), req.getDiscountType())
                || !Objects.equals(voucher.getStatus(), req.getStatus())
                || !Objects.equals(voucher.getMaxDiscountValue(), targetMaxDiscountValue)
                || !Objects.equals(currentTicketTypeIds, targetTicketTypeIds);
    }

    @Override
    @Transactional(readOnly = true)
    public VoucherDTO findVoucherById(String id) {
        Voucher voucher = Optional.ofNullable(voucherRepository.findVoucherById(id))
                .orElseThrow(() -> new AppException(ErrorCode.VOUCHER_NOT_FOUND));
        return voucherMapper.toDTO(voucher);
    }

    @Override
    @Transactional(readOnly = true)
    public VoucherDTO findVoucherOfShowByCode(String showId, String code) {
        Show show = Optional.ofNullable(showRepository.findShowById(showId))
                .orElseThrow(() -> new AppException(ErrorCode.SHOW_NOT_FOUND));
        Voucher voucher = Optional.ofNullable(voucherRepository.findVoucherByCode(code))
                .orElseThrow(() -> new AppException(ErrorCode.VOUCHER_NOT_FOUND));
        // validate voucher
        validateVoucher(voucher);
        // Kiểm tra xem voucher đó có phải của show đó hay không
        if (voucher.getScope() == VoucherScope.ORGANIZER && !voucher.getShow().getId().equals(show.getId())) {
            throw new AppException(ErrorCode.VOUCHER_NOT_APPLICABLE);
        }
        return voucherMapper.toDTO(voucher);
    }

    @Override
    @Transactional(readOnly = true)
    public List<VoucherDTO> findVoucherByShowIdOrVoucherSystem(String showId) {
        List<Voucher> vouchers = voucherRepository.findVoucherByShowIdOrSystem(showId);
        return vouchers.stream()
                .map(voucherMapper::toDTO)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public Page<VoucherDTO> getVouchersSearch(SearchVoucherReq req) {
        Pageable pageable = PageRequest.of(req.getPage() - 1, req.getSize());
        Specification<Voucher> spec = buildSearchSpecification(req).and(VoucherSpecifiation.fetchDetails());
        Page<Voucher> vouchers = voucherRepository.findAll(spec, pageable);
        return vouchers.map(voucherMapper::toDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<VoucherDTO> getVouchersSearchForMe(SearchVoucherReq req) {
        String userId = securityUtils.getCurrentUserId();
        Pageable pageable = PageRequest.of(req.getPage() - 1, req.getSize());
        Specification<Voucher> spec = buildSearchSpecification(req)
                .and(VoucherSpecifiation.hasEventOwnerOrCreator(userId))
                .and(VoucherSpecifiation.fetchDetails());
        Page<Voucher> vouchers = voucherRepository.findAll(spec, pageable);
        return vouchers.map(voucherMapper::toDTO);
    }

    private Specification<Voucher> buildSearchSpecification(SearchVoucherReq req) {
        Specification<Voucher> spec = (root, query, cb) -> cb.conjunction();
        if (req.getKeyword() != null && !req.getKeyword().isEmpty()) {
            spec = spec.and(Specification.anyOf(VoucherSpecifiation.hasName(req.getKeyword()),
                    VoucherSpecifiation.hasCode(req.getKeyword()),
                    VoucherSpecifiation.hasId(req.getKeyword()),
                    VoucherSpecifiation.hasShowId(req.getKeyword())));
        }
        String status = req.getStatus().toUpperCase();
        switch (status) {
            case "DELETED":
                spec = spec.and(VoucherSpecifiation.isDeleted());
                break;

            case "ALL":
                spec = spec.and(VoucherSpecifiation.isNotDeleted());
                break;

            default:
                VoucherStatus statusEnum = VoucherStatus.valueOf(status);
                spec = spec.and(VoucherSpecifiation.hasStatus(statusEnum))
                        .and(VoucherSpecifiation.isNotDeleted());
                break;
        }
        return spec;
    }

    @Override
    @Transactional
    public void deleteVoucher(String id) {
        String deletorId = securityUtils.getCurrentUserId();
        Voucher voucher = Optional.ofNullable(voucherRepository.findVoucherById(id))
                .orElseThrow(() -> new AppException(ErrorCode.VOUCHER_NOT_FOUND));
        if (voucher.getDeletedAt() != null) {
            throw new AppException(ErrorCode.VOUCHER_ALREADY_DELETED);
        }
        if (voucher.getUsedQuantity() > 0 || voucher.getReservedQuantity() > 0
                || reservationRepository.existsByVoucherIdAndDeletedAtIsNull(id)) {
            throw new AppException(ErrorCode.VOUCHER_HAS_RESERVATIONS);
        }
        long currentVersion = voucher.getVersion() != null ? voucher.getVersion() : 0L;
        int updated = voucherRepository.claimVersion(voucher.getId(), currentVersion);
        if (updated == 0) {
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        voucher.setVersion(currentVersion + 1L);
        voucher.setName(voucher.getName() + "-deleted-" + System.currentTimeMillis());
        voucher.setCode(voucher.getCode() + "-deleted-" + System.currentTimeMillis());
        voucher.setUpdatedAt(LocalDateTime.now());
        voucher.setUpdatedBy(deletorId);
        voucher.setDeletedAt(LocalDateTime.now());
        voucher.setDeletedBy(deletorId);
        voucherRepository.save(voucher);
    }

    @Override
    @Transactional
    public void restoreVoucher(String id) {
        String restorId = securityUtils.getCurrentUserId();
        Voucher voucher = Optional.ofNullable(voucherRepository.findVoucherById(id))
                .orElseThrow(() -> new AppException(ErrorCode.VOUCHER_NOT_FOUND));
        if (voucher.getDeletedAt() == null) {
            throw new AppException(ErrorCode.VOUCHER_NOT_IN_TRASH);
        }
        String name = voucher.getName().replaceAll("-deleted-\\d+$", "");
        String code = voucher.getCode().replaceAll("-deleted-\\d+$", "");
        if (voucherRepository.existsByNameAndIdNot(name, id) ||
                voucherRepository.existsByCodeAndIdNot(code, id)) {
            throw new AppException(ErrorCode.CATEGORY_EXISTS);
        }
        long currentVersion = voucher.getVersion() != null ? voucher.getVersion() : 0L;
        int updated = voucherRepository.claimVersion(voucher.getId(), currentVersion);
        if (updated == 0) {
            throw new AppException(ErrorCode.CONCURRENT_UPDATE);
        }
        voucher.setVersion(currentVersion + 1L);
        voucher.setName(name);
        voucher.setCode(code);
        voucher.setUpdatedAt(LocalDateTime.now());
        voucher.setUpdatedBy(restorId);
        voucher.setDeletedAt(null);
        voucher.setDeletedBy(null);
        voucherRepository.save(voucher);
    }

    @Override
    public void validateVoucherForReservation(Voucher voucher, Reservation reservation) {
        if (voucher == null) {
            throw new AppException(ErrorCode.VOUCHER_NOT_FOUND);
        }

        // 1. Validate basic voucher.
        validateVoucher(voucher);

        // 2. Scope — voucher của show khác không dùng được
        if (voucher.getScope() == VoucherScope.ORGANIZER) {
            String voucherShowId = voucher.getShow() != null ? voucher.getShow().getId() : null;
            String reservationShowId = reservation.getShow() != null ? reservation.getShow().getId() : null;
            if (voucherShowId == null || !voucherShowId.equals(reservationShowId))
                throw new AppException(ErrorCode.VOUCHER_NOT_APPLICABLE);

            if (voucher.getTicketTypes() != null && !voucher.getTicketTypes().isEmpty()
                    && reservation.getItems() != null && !reservation.getItems().isEmpty()) {
                boolean hasEligibleItem = reservation.getItems().stream()
                        .anyMatch(item -> item.getTicketType() != null && voucher.getTicketTypes().stream()
                                .anyMatch(tt -> tt.getId().equals(item.getTicketType().getId())));
                if (!hasEligibleItem) {
                    throw new AppException(ErrorCode.VOUCHER_NOT_APPLICABLE);
                }
            }
        }

        // 3. minOrderValue
        if (reservation.getTotalAmount() < voucher.getMinOrderValue())
            throw new AppException(ErrorCode.VOUCHER_MIN_ORDER_NOT_MET);
    }

    @Override
    public void validateVoucher(Voucher voucher) {
        LocalDateTime now = LocalDateTime.now();

        // 1. Trạng thái
        if (voucher.getStatus() != VoucherStatus.ACTIVE)
            throw new AppException(ErrorCode.VOUCHER_NOT_ACTIVE);

        // 2. Thời gian hiệu lực
        if (now.isBefore(voucher.getStartTime()))
            throw new AppException(ErrorCode.VOUCHER_NOT_STARTED);
        if (now.isAfter(voucher.getEndTime()))
            throw new AppException(ErrorCode.VOUCHER_EXPIRED);

        // 3. Kiểm tra số lượng
        if ((voucher.getIsUnlimited() == null || !voucher.getIsUnlimited())
                && voucher.getReservedQuantity() >= voucher.getQuantity()) {
            throw new AppException(ErrorCode.VOUCHER_EXHAUSTED);
        }
    }

    @Override
    public void reserveVoucher(String voucherId) {
        if (voucherId == null || voucherId.isBlank()) {
            throw new AppException(ErrorCode.VOUCHER_NOT_FOUND);
        }
        int updated = voucherRepository.increaseReservedQuantity(voucherId);
        if (updated == 0) {
            throw new AppException(ErrorCode.VOUCHER_EXHAUSTED);
        }
    }

    @Override
    public void release(String voucherId) {
        if (voucherId == null || voucherId.isBlank()) {
            return;
        }
        voucherRepository.decreaseReservedQuantity(voucherId);
    }

    public Map<String, String> validateCreate(CreateVoucherReq req) {

        Map<String, String> errors = new HashMap<>();

        if (req.getName() == null || req.getName().trim().isEmpty()) {
            errors.put("name", "Tên voucher không được để trống");
        }
        if (req.getCode() == null || req.getCode().trim().isEmpty()) {
            errors.put("code", "Mã voucher không được để trống");
        } else if (req.getCode().trim().length() < 3) {
            errors.put("code", "Mã voucher phải ít nhất 3 ký tự");
        }
        if (req.getIsUnlimited() == null || !req.getIsUnlimited()) {
            if (req.getQuantity() == null) {
                errors.put("quantity", "Số lượng không được để trống");
            } else if (req.getQuantity() <= 0) {
                errors.put("quantity", "Số lượng phải lớn hơn 0");
            }
        }
        if (req.getDiscountValue() == null) {
            errors.put("discountValue", "Giá trị giảm không được để trống");
        } else if (req.getDiscountValue() <= 0) {
            errors.put("discountValue", "Giá trị giảm phải lớn hơn 0");
        }
        if (req.getMinOrderValue() == null) {
            errors.put("minOrderValue", "Giá trị tối thiểu không được để trống");
        } else if (req.getMinOrderValue() < 0) {
            errors.put("minOrderValue", "Giá trị tối thiểu không được âm");
        }

        if (req.getStartTime() == null) {
            errors.put("startTime", "Vui lòng chọn ngày bắt đầu");
        }
        if (req.getEndTime() == null) {
            errors.put("endTime", "Vui lòng chọn ngày kết thúc");
        }
        if (req.getStartTime() != null && req.getEndTime() != null) {
            if (!req.getEndTime().isAfter(req.getStartTime())) {
                errors.put("endTime", "Ngày kết thúc phải sau ngày bắt đầu");
            }
            if (req.getStartTime().isBefore(LocalDateTime.now().minusMinutes(10))) {
                errors.put("startTime", "Ngày bắt đầu không được ở trong quá khứ");
            }
        }

        // discount
        if (req.getDiscountType() == DiscountType.PERCENT) {
            if (req.getDiscountValue() != null && req.getDiscountValue() > 100) {
                errors.put("discountValue", "Phần trăm giảm không được > 100%");
            }

            if (req.getMaxDiscountValue() != null && req.getMaxDiscountValue() <= 0) {
                errors.put("maxDiscountValue", "Giảm tối đa phải > 0");
            }
        }

        if (req.getDiscountType() == DiscountType.VALUE) {
            if (req.getMaxDiscountValue() != null) {
                errors.put("maxDiscountValue", "VALUE không dùng max discount");
            }
        }

        // scope
        if (req.getScope() == VoucherScope.ORGANIZER) {
            if (req.getShowId() == null || req.getShowId().isEmpty()) {
                errors.put("showId", "Vui lòng chọn suất diễn");
            }

            if (req.getTicketTypeIds() == null || req.getTicketTypeIds().isEmpty()) {
                errors.put("ticketTypeIds", "Vui lòng chọn ít nhất một loại vé");
            }
        }

        if (req.getScope() == VoucherScope.SYSTEM) {
            if (req.getShowId() != null) {
                errors.put("showId", "Voucher hệ thống không được có show");
            }

            if (req.getTicketTypeIds() != null && !req.getTicketTypeIds().isEmpty()) {
                errors.put("ticketTypeIds", "Voucher hệ thống không áp dụng theo loại vé");
            }
        }

        return errors;
    }

    public Map<String, String> validateUpdate(UpdateVoucherReq req, Voucher voucher) {

        Map<String, String> errors = new HashMap<>();

        if (req.getName() == null || req.getName().trim().isEmpty()) {
            errors.put("name", "Tên voucher không được để trống");
        }
        if (req.getCode() == null || req.getCode().trim().isEmpty()) {
            errors.put("code", "Mã voucher không được để trống");
        } else if (req.getCode().trim().length() < 3) {
            errors.put("code", "Mã voucher phải ít nhất 3 ký tự");
        }
        if (req.getIsUnlimited() == null || !req.getIsUnlimited()) {
            if (req.getQuantity() == null) {
                errors.put("quantity", "Số lượng không được để trống");
            } else if (req.getQuantity() <= 0) {
                errors.put("quantity", "Số lượng phải lớn hơn 0");
            }
        }
        if (req.getDiscountValue() == null) {
            errors.put("discountValue", "Giá trị giảm không được để trống");
        } else if (req.getDiscountValue() <= 0) {
            errors.put("discountValue", "Giá trị giảm phải lớn hơn 0");
        }
        if (req.getMinOrderValue() == null) {
            errors.put("minOrderValue", "Giá trị tối thiểu không được để trống");
        } else if (req.getMinOrderValue() < 0) {
            errors.put("minOrderValue", "Giá trị tối thiểu không được âm");
        }

        if (req.getStartTime() == null) {
            errors.put("startTime", "Vui lòng chọn ngày bắt đầu");
        }
        if (req.getEndTime() == null) {
            errors.put("endTime", "Vui lòng chọn ngày kết thúc");
        }
        if (req.getStartTime() != null && req.getEndTime() != null) {
            if (!req.getEndTime().isAfter(req.getStartTime())) {
                errors.put("endTime", "Ngày kết thúc phải sau ngày bắt đầu");
            }
        }

        boolean isStarted = voucher.getStartTime().isBefore(LocalDateTime.now());

        DiscountType type = req.getDiscountType() != null
                ? req.getDiscountType()
                : voucher.getDiscountType();

        if (type == DiscountType.PERCENT) {

            if (req.getDiscountValue() != null && req.getDiscountValue() > 100) {
                errors.put("discountValue", "Phần trăm giảm không được > 100%");
            }

            if (req.getMaxDiscountValue() != null && req.getMaxDiscountValue() <= 0) {
                errors.put("maxDiscountValue", "Giảm tối đa phải > 0");
            }
        }

        if (type == DiscountType.VALUE) {

            if (req.getMaxDiscountValue() != null) {
                errors.put("maxDiscountValue", "VALUE không dùng max discount");
            }
        }

        // SCOPE
        if (voucher.getScope() == VoucherScope.ORGANIZER) {

            if (req.getTicketTypeIds() == null || req.getTicketTypeIds().isEmpty()) {
                errors.put("ticketTypeIds", "Vui lòng chọn ít nhất một loại vé");
            }

        } else {
            if (req.getTicketTypeIds() != null && !req.getTicketTypeIds().isEmpty()) {
                errors.put("ticketTypeIds", "Voucher hệ thống không áp dụng theo loại vé");
            }
        }

        if (req.getStatus() != null) {
            if (voucher.getStatus() == VoucherStatus.ACTIVE
                    && req.getStatus() == VoucherStatus.DRAFT) {

                if (voucher.getReservedQuantity() > 0) {
                    errors.put("status", "Voucher đã có người giữ, không thể chuyển về DRAFT");
                }
            }
        }

        // Kiểm tra việc update số lượng
        if (req.getQuantity() != null && req.getQuantity() < voucher.getReservedQuantity()) {
            errors.put("quantity", "Số lượng phải lớn hơn " + voucher.getReservedQuantity());
        }

        if (isStarted && voucher.getStatus() == VoucherStatus.ACTIVE) {

            // không cho đổi loại giảm
            if (req.getDiscountType() != null &&
                    req.getDiscountType() != voucher.getDiscountType()) {
                errors.put("discountType", "Voucher đã bắt đầu, không được đổi loại giảm giá");
            }

            // không cho đổi giá trị giảm
            if (req.getDiscountValue() != null && !Objects.equals(req.getDiscountValue(), voucher.getDiscountValue())) {
                errors.put("discountValue", "Voucher đã bắt đầu, không được đổi giá trị giảm");
            }

            // không cho đổi min order
            if (req.getMinOrderValue() != null && !Objects.equals(req.getMinOrderValue(), voucher.getMinOrderValue())) {
                errors.put("minOrderValue", "Voucher đã bắt đầu, không được đổi giá trị tối thiểu");
            }

            // không cho đổi max discount
            if (!Objects.equals(req.getMaxDiscountValue(), voucher.getMaxDiscountValue())) {
                errors.put("maxDiscountValue", "Voucher đã bắt đầu, không được đổi giảm tối đa");
            }

            // không cho đổi ticket
            if (voucher.getScope() == VoucherScope.ORGANIZER &&
                    req.getTicketTypeIds() != null &&
                    !Objects.equals(req.getTicketTypeIds(),
                            voucher.getTicketTypes().stream().map(TicketType::getId).collect(Collectors.toList()))) {
                errors.put("ticketTypeIds", "Voucher đã bắt đầu, không được đổi loại vé");
            }
        }

        return errors;
    }

}
