package com.example.event.service.Impl;

import com.example.event.producer.TicketEmailProducer;
import com.example.event.config.VNPayConfig;
import com.example.event.config.security.SecurityUtils;
import com.example.event.constant.*;
import com.example.event.dto.ReservationDTO;
import com.example.event.dto.TicketSummaryDTO;
import com.example.event.entity.*;
import com.example.event.exception.AppException;
import com.example.event.repository.PaymentRepository;
import com.example.event.repository.ReservationRepository;
import com.example.event.service.*;
import com.example.event.util.VNPayUtil;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service("VNPAY")
@RequiredArgsConstructor
@Slf4j
public class VNPaymentServiceImpl implements PaymentService {
    private final VNPayUtil vnPayUtil;
    private final VNPayConfig vnPayConfig;
    private final ReservationRepository reservationRepository;
    private final EventInteractionService eventInteractionService;
    private final PaymentRepository paymentRepository;
    private final TicketService ticketService;
    private final SimpMessagingTemplate messagingTemplate;
    private final TicketEmailProducer ticketEmailProducer;
    private final TicketQueueService ticketQueueService;
    private final SecurityUtils securityUtils;
    private final DistributedLockService distributedLockService;
    private final ReservationTimeoutScheduleService reservationTimeoutScheduleService;
    private final TransactionTemplate transactionTemplate;
    private final EntityManager entityManager;
    private static final Map<String, String> VNPAY_MESSAGES;
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter VNP_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final String RESERVATION_LOCK_KEY_FORMAT = "RESERVATION_LOCK:%s";
    private static final long PAYMENT_LOCK_WAIT_SECONDS = 1L;
    private static final long PAYMENT_LOCK_LEASE_SECONDS = 10L;
    private static final long PAYMENT_EXPIRY_BUFFER_SECONDS = 90;
    private static final long VNPAY_LINK_MAX_TTL_MINUTES = 15L;

    static {
        Map<String, String> tempMap = new HashMap<>();
        tempMap.put("00", "Giao dịch thành công");
        tempMap.put("01", "Giao dịch chưa hoàn tất");
        tempMap.put("02", "Giao dịch bị lỗi");
        tempMap.put("04", "Giao dịch đảo (Đã trừ tiền nhưng chưa thành công tại VNPAY)");
        tempMap.put("05", "VNPAY đang xử lý hoàn tiền");
        tempMap.put("06", "VNPAY đã gửi yêu cầu hoàn tiền sang Ngân hàng");
        tempMap.put("07", "Giao dịch bị nghi ngờ gian lận");
        tempMap.put("09", "Giao dịch hoàn trả bị từ chối");
        tempMap.put("10", "Khách hàng xác thực thông tin thẻ/tài khoản không đúng quá 3 lần");
        tempMap.put("11", "Đã hết hạn chờ thanh toán");
        tempMap.put("12", "Thẻ/Tài khoản bị khóa");
        tempMap.put("13", "Quý khách nhập sai mật khẩu xác thực giao dịch (OTP)");
        tempMap.put("24", "Khách hàng hủy giao dịch");
        tempMap.put("51", "Tài khoản của quý khách không đủ số dư để thực hiện giao dịch");
        tempMap.put("65", "Tài khoản đã vượt quá hạn mức giao dịch trong ngày");
        tempMap.put("75", "Ngân hàng thanh toán đang bảo trì");
        tempMap.put("79", "Nhập sai mật khẩu thanh toán quá số lần quy định");
        tempMap.put("99", "Các lỗi khác");
        VNPAY_MESSAGES = Collections.unmodifiableMap(tempMap);
    }

    /**
     * Tạo URL thanh toán VNPay.
     * Sử dụng Redisson Distributed Lock + DB Pessimistic Lock.
     */
    @Override
    public String createPaymentUrl(ReservationDTO reservationDTO, HttpServletRequest httpRequest) {
        String currentUserId = securityUtils.getCurrentUserId();
        if (currentUserId == null) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }

        if (reservationDTO == null || reservationDTO.getId() == null || reservationDTO.getId().isBlank()) {
            log.warn("[PAYMENT] User {} gửi yêu cầu tạo thanh toán thiếu reservationId", currentUserId);
            throw new AppException(ErrorCode.RESERVATION_NOT_FOUND);
        }

        if (reservationDTO == null || reservationDTO.getId() == null || reservationDTO.getId().isBlank()) {
            log.warn("[PAYMENT] User {} gửi yêu cầu tạo thanh toán thiếu reservationId", currentUserId);
            throw new AppException(ErrorCode.RESERVATION_NOT_FOUND);
        }

        String reservationId = reservationDTO.getId();
        String clientIpAddress = vnPayUtil.getIpAddress(httpRequest);
        String lockKey = String.format(RESERVATION_LOCK_KEY_FORMAT, reservationId);

        String paymentUrl = distributedLockService.executeWithLock(
                lockKey,
                PAYMENT_LOCK_WAIT_SECONDS,
                PAYMENT_LOCK_LEASE_SECONDS,
                ErrorCode.DUPLICATE_PAYMENT_REQUEST_IN_PROGRESS,
                () -> transactionTemplate.execute(
                        status -> createPaymentInTransaction(reservationId, currentUserId, clientIpAddress)));

        if (paymentUrl == null) {
            log.error("[PAYMENT] Kết quả tạo Payment URL bị null bất thường | ReservationId={} | UserId={}",
                    reservationId, currentUserId);
            throw new AppException(ErrorCode.SYSTEM_ERROR);
        }

        return paymentUrl;
    }

    private String createPaymentInTransaction(
            String reservationId,
            String currentUserId,
            String clientIpAddress) {
        LocalDateTime now = LocalDateTime.now();

        Reservation reservation = Optional.ofNullable(reservationRepository.findReservationByIdForUpdate(reservationId))
                .orElseThrow(() -> {
                    log.warn("[PAYMENT] User {} | Reservation {} không tìm thấy được đơn đặt.",
                            currentUserId, reservationId);
                    return new AppException(ErrorCode.RESERVATION_NOT_FOUND);
                });

        // Validate quyền sở hữu và dữ liệu reservation
        validateReservationForPayment(reservation, currentUserId, now);

        // Tính thời gian hết hạn thanh toán (sớm hơn reservation 90s để chống race
        // condition callback, và không vượt quá giới hạn tối đa 15 phút của link VNPay)
        LocalDateTime reservationPayDeadline = reservation.getExpiresAt().minusSeconds(PAYMENT_EXPIRY_BUFFER_SECONDS);
        long remainingPaymentSeconds = java.time.Duration.between(now, reservationPayDeadline).getSeconds();
        if (remainingPaymentSeconds <= 0) {
            log.warn("[PAYMENT] Reservation {} đã hết hạn thanh toán (buffer {}s) | expiresAt={} | paymentExpiresAt={}",
                    reservationId, PAYMENT_EXPIRY_BUFFER_SECONDS, reservation.getExpiresAt(), reservationPayDeadline);
            throw new AppException(ErrorCode.RESERVATION_EXPIRED);
        }

        LocalDateTime vnpayLinkMaxExpiry = now.plusMinutes(VNPAY_LINK_MAX_TTL_MINUTES);
        LocalDateTime paymentExpiresAt = reservationPayDeadline.isBefore(vnpayLinkMaxExpiry)
                ? reservationPayDeadline
                : vnpayLinkMaxExpiry;

        // Chặn nếu đơn đã có Payment thành công hoặc đang/đã hoàn tiền
        if (paymentRepository.existsByReservation_IdAndStatusIn(
                reservationId,
                List.of(PaymentStatus.SUCCESS, PaymentStatus.REFUND_PENDING, PaymentStatus.REFUNDED))) {
            log.warn("[PAYMENT] Reservation {} đã có giao dịch hoàn tất/hoàn tiền, không thể tạo link thanh toán.",
                    reservationId);
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE);
        }

        // Lấy tất cả Payment PENDING hiện có, chọn bản ghi mới nhất
        // cùng số tiền, còn hạn và có sẵn URL để trả về; mọi bản ghi PENDING khác
        // đều chuyển sang SUPERSEDED.
        List<Payment> pendingPayments = paymentRepository
                .findAllByReservation_IdAndStatusInOrderByCreatedAtDesc(reservationId, List.of(PaymentStatus.PENDING));
        if (!pendingPayments.isEmpty()) {
            Payment reusablePayment = null;
            List<String> supersedeIds = new ArrayList<>();

            for (Payment pending : pendingPayments) {
                boolean canReuse = reusablePayment == null
                        && pending.getDeletedAt() == null
                        && Objects.equals(pending.getFinalAmount(), reservation.getFinalAmount())
                        && pending.getMethod() == PaymentMethod.VNPAY
                        && pending.getExpiresAt() != null
                        && pending.getExpiresAt().isAfter(now)
                        && pending.getPaymentUrl() != null
                        && !pending.getPaymentUrl().isBlank();

                if (canReuse) {
                    reusablePayment = pending;
                } else {
                    supersedeIds.add(pending.getId());
                }
            }

            if (!supersedeIds.isEmpty()) {
                int updatedCount = paymentRepository.markPendingAsSupersededByIds(supersedeIds, now, currentUserId);
                log.info("[PAYMENT] Đã chuyển {} Payment PENDING cũ sang trạng thái SUPERSEDED cho Reservation {}",
                        updatedCount, reservationId);
            }

            if (reusablePayment != null) {
                log.info("[PAYMENT] Tái sử dụng Payment {} (TxnRef: {}) cho Reservation {}",
                        reusablePayment.getId(), reusablePayment.getTxnRef(), reservationId);
                return reusablePayment.getPaymentUrl();
            }
        }

        // Tạo Payment mới ở trạng thái PENDING theo số tiền đã chốt trên Reservation
        Payment payment = buildPendingPayment(reservation, now, paymentExpiresAt);
        String paymentUrl = buildPaymentUrl(payment, clientIpAddress);
        paymentRepository.save(payment);
        log.info("[PAYMENT] User {} | Payment {} | TxnRef {} đã được lưu",
                currentUserId, payment.getId(), payment.getTxnRef());
        return paymentUrl;
    }

    /**
     * Tiếp nhận dữ liệu trả về từ VNPay (Return URL / IPN), xác thực chữ ký
     * (Checksum) và chuẩn hóa dữ liệu.
     */
    @Override
    public Map<String, String> processReturn(HttpServletRequest request) {
        Map<String, String> fields = new HashMap<>();
        for (Enumeration<String> params = request.getParameterNames(); params.hasMoreElements();) {
            String fieldName = params.nextElement();
            String fieldValue = request.getParameter(fieldName);
            if ((fieldValue != null) && (fieldValue.length() > 0)) {
                fields.put(fieldName, fieldValue);
            }
        }

        String vnp_SecureHash = request.getParameter("vnp_SecureHash");
        fields.remove("vnp_SecureHash");
        List<String> fieldNames = new ArrayList<>(fields.keySet());
        Collections.sort(fieldNames);

        StringBuilder hashData = new StringBuilder();
        Iterator<String> itr = fieldNames.iterator();
        while (itr.hasNext()) {
            try {
                String fieldName = itr.next();
                String fieldValue = fields.get(fieldName);
                if ((fieldValue != null) && (fieldValue.length() > 0)) {
                    hashData.append(fieldName).append("=")
                            .append(URLEncoder.encode(fieldValue, StandardCharsets.US_ASCII.toString()));
                    if (itr.hasNext()) {
                        hashData.append("&");
                    }
                }
            } catch (UnsupportedEncodingException e) {
                throw new RuntimeException(e);
            }
        }

        // Kiểm tra chữ ký bảo mật với secret key
        String signValue = vnPayUtil.hmacSHA512(vnPayConfig.getSecretKey(), hashData.toString());
        Map<String, String> result = new HashMap<>();
        if (signValue.equals(vnp_SecureHash)) {
            result.put("status", "OK");
            result.put("message", "Thanh toán thành công");
            result.put("txnRef", fields.get("vnp_TxnRef"));
            result.put("transactionNo", fields.get("vnp_TransactionNo"));
            result.put("bankCode", fields.get("vnp_BankCode"));
            result.put("amount", fields.get("vnp_Amount"));
            result.put("payDate", fields.get("vnp_PayDate"));
            result.put("orderInfo", fields.get("vnp_OrderInfo"));
            result.put("responseCode", fields.get("vnp_ResponseCode"));
        } else {
            result.put("status", "FAILED");
            result.put("message", "Chữ ký không hợp lệ");
        }
        return result;
    }

    /**
     * Xử lý kết quả thanh toán từ callback VNPay: xác thực đầu vào, khóa dòng
     * theo thứ tự Reservation -> Payment, bỏ qua idempotent nếu callback trùng và
     * cập nhật giao dịch cùng nghiệp vụ sau thanh toán.
     */
    @Override
    @Transactional
    public void processPayment(Map<String, String> result) {
        String txnRef = result.get("txnRef");
        String responseCode = result.get("responseCode");

        // Kiểm tra chữ ký và tham số txnRef từ callback
        if (!"OK".equals(result.get("status"))) {
            log.warn("[PAYMENT] Chữ ký VNPay không hợp lệ: {}", result.get("message"));
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE, "Chữ ký giao dịch VNPay không hợp lệ.");
        }

        if (txnRef == null || txnRef.isBlank()) {
            log.warn("[PAYMENT] Thiếu txnRef trong callback VNPay");
            throw new AppException(ErrorCode.PAYMENT_NOT_FOUND);
        }

        // Tra cứu Payment theo txnRef (UUID), sau đó clear L1 cache để câu lock phía
        // dưới luôn đọc dữ liệu mới nhất từ DB
        Payment payment = paymentRepository.findByTxnRef(txnRef)
                .orElseThrow(() -> {
                    log.warn("[PAYMENT] Không tìm thấy Payment với txnRef: {}", txnRef);
                    return new AppException(ErrorCode.PAYMENT_NOT_FOUND);
                });
        String paymentId = payment.getId();
        String reservationId = payment.getReservation() != null ? payment.getReservation().getId() : null;
        if (reservationId == null) {
            log.warn("[PAYMENT] Payment {} không gắn với Reservation nào (txnRef: {})", paymentId, txnRef);
            throw new AppException(ErrorCode.RESERVATION_NOT_FOUND);
        }
        entityManager.clear();

        // Khóa dòng pessimistic theo đúng thứ tự Reservation -> Payment (tránh AB-BA
        // deadlock)
        Reservation reservation = Optional.ofNullable(reservationRepository.findReservationByIdForUpdate(reservationId))
                .orElseThrow(() -> {
                    log.warn("[PAYMENT] Không tìm thấy Reservation với ID: {}", reservationId);
                    return new AppException(ErrorCode.RESERVATION_NOT_FOUND);
                });

        payment = Optional.ofNullable(paymentRepository.findPaymentByIdForUpdate(paymentId))
                .orElseThrow(() -> {
                    log.warn("[PAYMENT] Không tìm thấy Payment với ID: {}", paymentId);
                    return new AppException(ErrorCode.PAYMENT_NOT_FOUND);
                });

        // Bỏ qua idempotent nếu giao dịch đã có kết quả cuối trước đó (VD: F5 trang
        // callback, IPN/Return URL trùng)
        PaymentStatus status = payment.getStatus();
        if (isFinalizedStatus(status)) {
            log.info("[PAYMENT] Giao dịch {} (TxnRef: {}) đã được xử lý trước đó (Status: {}). Bỏ qua callback trùng.",
                    payment.getId(), txnRef, status);
            return;
        }

        // Nếu Payment đã bị đóng nội bộ (EXPIRED, CANCELLED, SUPERSEDED, UNPAID):
        // - Callback không phải "00" (chưa trừ tiền) -> bỏ qua, giữ nguyên trạng thái
        // cũ
        // - Callback là "00" (đã trừ tiền thật) -> vẫn đi tiếp để ghi nhận giao dịch và
        // chuyển sang REFUND_PENDING
        if (isClosedBeforeCallback(status) && !"00".equals(responseCode)) {
            log.info(
                    "[PAYMENT] Giao dịch {} (TxnRef: {}, Status: {}) nhận callback thất bại (responseCode={}). Giữ nguyên trạng thái cũ.",
                    payment.getId(), txnRef, status, responseCode);
            return;
        }

        // Chặn các trạng thái lạ (nếu sau này bổ sung enum mới chưa xử lý ở callback)
        if (status != PaymentStatus.PENDING && !isClosedBeforeCallback(status)) {
            log.warn("[PAYMENT] Giao dịch {} có trạng thái không hỗ trợ xử lý callback (Status: {}).",
                    payment.getId(), status);
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE);
        }

        // Kiểm tra trạng thái/số tiền, cập nhật chi tiết Payment và kích hoạt nghiệp
        // vụ sau thanh toán
        validatePaymentState(payment, result);
        updatePaymentDetails(payment, reservation, result, responseCode);
        handlePostPaymentBusiness(payment, reservation, responseCode);
    }

    private boolean isFinalizedStatus(PaymentStatus status) {
        return status == PaymentStatus.SUCCESS
                || status == PaymentStatus.FAILED
                || status == PaymentStatus.REFUND_PENDING
                || status == PaymentStatus.REFUNDED;
    }

    private boolean isClosedBeforeCallback(PaymentStatus status) {
        return status == PaymentStatus.EXPIRED
                || status == PaymentStatus.CANCELLED
                || status == PaymentStatus.SUPERSEDED
                || status == PaymentStatus.UNPAID;
    }

    /**
     * Kiểm tra trạng thái và số tiền của Payment để tránh xử lý sai lệch số tiền.
     */
    private void validatePaymentState(Payment payment, Map<String, String> result) {
        boolean isPending = payment.getStatus() == PaymentStatus.PENDING;
        boolean isClosedWithSuccess = isClosedBeforeCallback(payment.getStatus())
                && "00".equals(result.get("responseCode"));
        if (!isPending && !isClosedWithSuccess) {
            log.info("[PAYMENT] Giao dịch {} không hợp lệ để xử lý callback (Status: {}).",
                    payment.getId(), payment.getStatus());
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE);
        }

        String amountStr = result.get("amount");
        long vnpAmount;
        try {
            if (amountStr == null || amountStr.isBlank()) {
                throw new AppException(ErrorCode.INVALID_AMOUNT);
            }
            vnpAmount = Long.parseLong(amountStr) / 100;
        } catch (NumberFormatException e) {
            log.warn("[PAYMENT] Định dạng vnp_Amount từ VNPay không hợp lệ: {}", amountStr);
            throw new AppException(ErrorCode.INVALID_AMOUNT);
        }

        if (!Objects.equals(payment.getFinalAmount(), vnpAmount)) {
            log.warn("[PAYMENT] Sai lệch số tiền thanh toán. DB: {}, VNPAY: {}",
                    payment.getFinalAmount(), vnpAmount);
            throw new AppException(ErrorCode.INVALID_AMOUNT);
        }
    }

    /**
     * Cập nhật thông tin chi tiết giao dịch từ VNPay vào bản ghi Payment.
     * Đối chiếu Payment với Reservation (trạng thái đơn, xóa mềm, số tiền);
     * nếu giao dịch thành công ("00") nhưng không khớp đơn thì chuyển sang
     * REFUND_PENDING.
     */
    private void updatePaymentDetails(
            Payment payment,
            Reservation reservation,
            Map<String, String> result,
            String responseCode) {
        LocalDateTime now = LocalDateTime.now();
        boolean isClosedPayment = isClosedBeforeCallback(payment.getStatus());
        boolean isAmountMismatch = !Objects.equals(payment.getFinalAmount(), reservation.getFinalAmount());
        boolean isReservationInvalidForFulfillment = reservation.getDeletedAt() != null
                || reservation.getStatus() != ReservationStatus.PENDING;

        PaymentStatus newStatus = PaymentStatus.FAILED;
        if ("00".equals(responseCode)) {
            newStatus = PaymentStatus.SUCCESS;
            if (isClosedPayment || isAmountMismatch || isReservationInvalidForFulfillment) {
                newStatus = PaymentStatus.REFUND_PENDING;
                log.warn(
                        "[PAYMENT] Giao dịch {} (TxnNo: {}, oldStatus={}) thành công nhưng không thể xuất vé cho Reservation {} (status={}, deletedAt={}, paymentAmount={}, reservationAmount={}). Chuyển Payment sang REFUND_PENDING.",
                        payment.getId(), result.get("transactionNo"), payment.getStatus(), reservation.getId(),
                        reservation.getStatus(), reservation.getDeletedAt(),
                        payment.getFinalAmount(), reservation.getFinalAmount());
                // TODO: Thêm logic hoàn tiền cho Payment đang ở trạng thái REFUND_PENDING tại
                // đây
            }
        }

        String txnRef = result.get("txnRef");
        if (txnRef != null && !txnRef.isBlank()) {
            payment.setTxnRef(txnRef);
        }
        payment.setStatus(newStatus);
        payment.setTransactionNo(result.get("transactionNo"));
        payment.setBankCode(result.get("bankCode"));
        payment.setMethod(PaymentMethod.VNPAY);
        payment.setResponseCode(responseCode);
        payment.setUpdatedAt(now);
        payment.setUpdatedBy(payment.getUser() != null ? payment.getUser().getId() : "vnpay-callback");

        String payDateStr = result.get("payDate");
        if (payDateStr != null && !payDateStr.isEmpty()) {
            try {
                LocalDateTime vnPayTime = LocalDateTime.parse(payDateStr, VNP_DATE_FORMATTER);
                payment.setPaidAt(vnPayTime.atZone(VN_ZONE)
                        .withZoneSameInstant(ZoneId.systemDefault())
                        .toLocalDateTime());
            } catch (Exception e) {
                log.error("[PAYMENT] Lỗi parse ngày thanh toán VNPay: {}", payDateStr, e);
            }
        }

        paymentRepository.save(payment);
    }

    /**
     * Xử lý các logic nghiệp vụ sau khi có kết quả thanh toán: cập nhật đơn đặt
     * chỗ, phát vé, gửi email, bắn WebSocket.
     */
    private void handlePostPaymentBusiness(Payment payment, Reservation reservation, String responseCode) {
        User user = reservation.getUser();
        Show show = reservation.getShow();
        Event event = show != null ? show.getEvent() : null;
        String resId = reservation.getId();
        LocalDateTime now = LocalDateTime.now();

        Map<String, String> socketData = new HashMap<>();
        socketData.put("reservationId", resId);

        if ("00".equals(responseCode)) {
            if (payment.getStatus() == PaymentStatus.REFUND_PENDING) {
                String refundReasonMessage;
                if (!Objects.equals(payment.getFinalAmount(), reservation.getFinalAmount())) {
                    refundReasonMessage = "Số tiền thanh toán không khớp với giá trị đơn hàng hiện tại. Hệ thống đã ghi nhận và sẽ tiến hành hoàn tiền cho quý khách.";
                } else if (reservation.getStatus() == ReservationStatus.PAID) {
                    refundReasonMessage = "Đơn hàng đã được thanh toán trước đó. Hệ thống đã ghi nhận giao dịch trùng và sẽ tiến hành hoàn tiền cho quý khách.";
                } else if (reservation.getStatus() == ReservationStatus.PENDING) {
                    refundReasonMessage = "Liên kết thanh toán này đã hết hạn hoặc bị thay thế trước khi giao dịch hoàn tất. Hệ thống đã ghi nhận và sẽ tiến hành hoàn tiền cho quý khách.";
                } else {
                    refundReasonMessage = "Đơn hàng đã hết hạn hoặc không còn hiệu lực trước khi thanh toán hoàn tất. Hệ thống đã ghi nhận và sẽ tiến hành hoàn tiền cho quý khách.";
                }

                socketData.put("status", "FAILED");
                socketData.put("message", refundReasonMessage);
                log.warn(
                        "[PAYMENT] Giao dịch {} thành công nhưng chuyển REFUND_PENDING cho đơn hàng {} (status={}). Không tiến hành xuất vé.",
                        payment.getId(), resId, reservation.getStatus());
                // TODO: Thêm logic hoàn tiền (ví dụ đẩy queue hoàn tiền) sau khi lưu
                // REFUND_PENDING tại đây
            } else {
                if (user != null && event != null) {
                    eventInteractionService.addInteraction(event.getId(), user.getId(), InteractionType.REGISTER);
                }
                reservation.setStatus(ReservationStatus.PAID);
                reservation.setUpdatedAt(now);
                reservationRepository.save(reservation);
                reservationTimeoutScheduleService.remove(resId);

                // Tạo vé và gửi toàn bộ theo đợt (batch) vào Redis stream để xử lý gửi email
                List<TicketSummaryDTO> tickets = ticketService.generateTickets(resId);
                ticketEmailProducer.sendReservationTickets(user, tickets);

                // Rời khỏi hàng đợi sau khi thanh toán thành công
                if (show != null && user != null) {
                    ticketQueueService.leaveQueue(show.getId(), user.getId());
                }

                socketData.put("status", "SUCCESS");
                socketData.put("message", "Thanh toán thành công");
            }
        } else {
            if (reservation.getStatus() == ReservationStatus.PAID) {
                log.info(
                        "[PAYMENT] Reservation {} đã PAID trước đó, bỏ qua bắn WebSocket FAILED cho Payment {} thất bại.",
                        resId, payment.getId());
                return;
            }
            socketData.put("status", "FAILED");
            socketData.put("message", VNPAY_MESSAGES.getOrDefault(responseCode, "Giao dịch thất bại"));
        }

        messagingTemplate.convertAndSend("/topic/reservations/" + resId + "/payment-response", socketData);
    }

    /**
     * Kiểm tra xóa mềm, quyền sở hữu và tính hợp lệ của đơn đặt chỗ
     * (thời hạn, trạng thái, sản phẩm vé, số tiền) trước khi tạo thanh toán.
     */
    private void validateReservationForPayment(Reservation reservation, String currentUserId, LocalDateTime now) {
        String resId = reservation.getId();

        // Đơn đã bị xóa mềm chưa
        if (reservation.getDeletedAt() != null) {
            log.warn("[PAYMENT] User {} | Reservation {} đã bị xóa.", currentUserId, resId);
            throw new AppException(ErrorCode.RESERVATION_NOT_FOUND);
        }

        // Chỉ duy nhất chủ nhân đơn hàng mới được tạo link thanh toán
        if (reservation.getUser() == null || !currentUserId.equals(reservation.getUser().getId())) {
            log.warn("[PAYMENT] User {} cố tình tạo thanh toán cho đơn của User {}",
                    currentUserId,
                    reservation.getUser() != null ? reservation.getUser().getId() : null);
            throw new AppException(ErrorCode.ACCESS_DENIED);
        }

        // Đơn có thời gian hết hạn thanh toán không
        if (reservation.getExpiresAt() == null) {
            log.warn("[PAYMENT] Reservation {} không có thời gian hết hạn thanh toán (status={}).",
                    resId, reservation.getStatus());
            throw new AppException(ErrorCode.RESERVATION_NOT_PAYABLE);
        }

        // Reservation còn hạn không
        if (now.isAfter(reservation.getExpiresAt())) {
            log.warn("[PAYMENT] Xác thực thanh toán thất bại: Đơn hàng {} đã hết hạn lúc {}", resId,
                    reservation.getExpiresAt());
            throw new AppException(ErrorCode.RESERVATION_EXPIRED);
        }

        // Trạng thái có hợp lệ để thanh toán không
        if (reservation.getStatus() != ReservationStatus.PENDING) {
            log.warn("[PAYMENT] Xác thực thanh toán thất bại: Đơn hàng {} có trạng thái {}, kỳ vọng PENDING", resId,
                    reservation.getStatus());
            throw new AppException(ErrorCode.RESERVATION_NOT_PAYABLE);
        }

        // Có items không
        if (reservation.getItems() == null || reservation.getItems().isEmpty()) {
            log.warn("[PAYMENT] Xác thực thanh toán thất bại: Đơn hàng {} không có sản phẩm vé (empty/null)",
                    resId);
            throw new AppException(ErrorCode.RESERVATION_HAS_NO_ITEMS);
        }

        // Số tiền hợp lệ không
        if (reservation.getFinalAmount() == null || reservation.getFinalAmount() <= 0) {
            log.warn("[PAYMENT] Xác thực thanh toán thất bại: Đơn hàng {} có số tiền cuối không hợp lệ: {}", resId,
                    reservation.getFinalAmount());
            throw new AppException(ErrorCode.INVALID_AMOUNT);
        }

        log.info("[PAYMENT] Xác thực thanh toán thành công cho đơn hàng: {}", resId);
    }

    /**
     * Khởi tạo bản ghi Payment ở trạng thái PENDING (chưa lưu DB) gắn với đơn đặt
     * chỗ.
     */
    private Payment buildPendingPayment(Reservation reservation, LocalDateTime now, LocalDateTime paymentExpiresAt) {
        User user = reservation.getUser();
        Payment newPayment = new Payment();
        newPayment.setTotalAmount(reservation.getTotalAmount());
        newPayment.setDiscountAmount(reservation.getDiscountAmount());
        newPayment.setFinalAmount(reservation.getFinalAmount());
        newPayment.setStatus(PaymentStatus.PENDING);
        newPayment.setMethod(PaymentMethod.VNPAY);
        newPayment.setExpiresAt(paymentExpiresAt);
        newPayment.setReservation(reservation);
        newPayment.setUser(reservation.getUser());

        newPayment.setCreatedAt(now);
        newPayment.setCreatedBy(user.getId());
        newPayment.setUpdatedAt(now);
        newPayment.setUpdatedBy(user.getId());
        return newPayment;
    }

    /**
     * Xây dựng URL thanh toán VNPay kèm các tham số cấu hình, thời gian hết hạn
     * và chữ ký số SHA-512.
     */
    private String buildPaymentUrl(Payment payment, String clientIpAddress) {
        String version = "2.1.0";
        String command = "pay";
        String orderType = "other";
        // Số tiền theo quy định của VNPay cần nhân với 100
        long amount = payment.getFinalAmount() * 100;
        String transactionReference = UUID.randomUUID().toString().replace("-", "");
        String terminalCode = vnPayConfig.getVnpTmnCode();

        LocalDateTime createTime = payment.getCreatedAt() != null ? payment.getCreatedAt() : LocalDateTime.now();
        ZonedDateTime nowVn = createTime
                .atZone(ZoneId.systemDefault())
                .withZoneSameInstant(VN_ZONE);
        String vnpCreateDate = nowVn.format(VNP_DATE_FORMATTER);
        ZonedDateTime expireVn = payment.getExpiresAt()
                .atZone(ZoneId.systemDefault())
                .withZoneSameInstant(VN_ZONE);

        Map<String, String> params = new HashMap<>();
        params.put("vnp_Version", version);
        params.put("vnp_Command", command);
        params.put("vnp_TmnCode", terminalCode);
        params.put("vnp_Amount", String.valueOf(amount));
        params.put("vnp_CurrCode", "VND");

        params.put("vnp_TxnRef", transactionReference);
        params.put("vnp_OrderInfo", "Thanh toan don hang: " + transactionReference);
        params.put("vnp_OrderType", orderType);

        params.put("vnp_Locale", "vn");
        params.put("vnp_ReturnUrl", vnPayConfig.getVnpReturnUrl());
        params.put("vnp_IpAddr", clientIpAddress);

        params.put("vnp_CreateDate", vnpCreateDate);
        params.put("vnp_ExpireDate", expireVn.format(VNP_DATE_FORMATTER));

        // Sắp xếp tham số theo alphabet và tạo Query String
        List<String> sortedFieldNames = new ArrayList<>(params.keySet());
        Collections.sort(sortedFieldNames);

        StringBuilder hashData = new StringBuilder();
        StringBuilder query = new StringBuilder();
        Iterator<String> itr = sortedFieldNames.iterator();

        while (itr.hasNext()) {
            String fieldName = itr.next();
            String fieldValue = params.get(fieldName);
            try {
                if ((fieldValue != null) && (fieldValue.length() > 0)) {
                    hashData.append(fieldName);
                    hashData.append('=');
                    hashData.append(URLEncoder.encode(fieldValue, StandardCharsets.US_ASCII.toString()));

                    query.append(URLEncoder.encode(fieldName, StandardCharsets.US_ASCII.toString()));
                    query.append('=');
                    query.append(URLEncoder.encode(fieldValue, StandardCharsets.US_ASCII.toString()));

                    if (itr.hasNext()) {
                        query.append('&');
                        hashData.append('&');
                    }
                }
            } catch (UnsupportedEncodingException e) {
                throw new RuntimeException(e);
            }
        }
        String queryUrl = query.toString();
        String secureHash = vnPayUtil.hmacSHA512(vnPayConfig.getSecretKey(), hashData.toString());
        queryUrl += "&vnp_SecureHash=" + secureHash;
        String paymentUrl = vnPayConfig.getVnpPayUrl() + "?" + queryUrl;
        payment.setTxnRef(transactionReference);
        payment.setVnpCreateDate(vnpCreateDate);
        payment.setPaymentUrl(paymentUrl);
        return paymentUrl;
    }

}
