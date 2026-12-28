package com.example.event.service.Impl;

import com.example.event.config.ZaloPayConfig;
import com.example.event.config.security.SecurityUtils;
import com.example.event.constant.ErrorCode;
import com.example.event.constant.InteractionType;
import com.example.event.constant.PaymentMethod;
import com.example.event.constant.PaymentStatus;
import com.example.event.constant.ReservationStatus;
import com.example.event.dto.ReservationDTO;
import com.example.event.dto.TicketSummaryDTO;
import com.example.event.entity.Event;
import com.example.event.entity.Payment;
import com.example.event.entity.Reservation;
import com.example.event.entity.Show;
import com.example.event.entity.User;
import com.example.event.exception.AppException;
import com.example.event.producer.TicketEmailProducer;
import com.example.event.repository.PaymentRepository;
import com.example.event.repository.ReservationRepository;
import com.example.event.service.DistributedLockService;
import com.example.event.service.EventInteractionService;
import com.example.event.service.PaymentService;
import com.example.event.service.ReservationTimeoutScheduleService;
import com.example.event.service.TicketQueueService;
import com.example.event.service.TicketService;
import com.example.event.util.ZaloPayUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Service("ZALOPAY")
@RequiredArgsConstructor
@Slf4j
public class ZaloPayPaymentServiceImpl implements PaymentService {
    private final ZaloPayConfig zaloPayConfig;
    private final ZaloPayUtil zaloPayUtil;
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
    private final ObjectMapper objectMapper;

    private final RestClient restClient = buildRestClient();

    private static final String ZALOPAY_SUCCESS_CODE = "1";
    private static final String RESERVATION_LOCK_KEY_FORMAT = "RESERVATION_LOCK:%s";
    private static final long PAYMENT_LOCK_WAIT_SECONDS = 1L;
    private static final long PAYMENT_LOCK_LEASE_SECONDS = 10L;
    private static final long PAYMENT_EXPIRY_BUFFER_SECONDS = 90L;
    private static final long ZALOPAY_LINK_MAX_TTL_MINUTES = 15L;
    private static final long ZALOPAY_MIN_EXPIRE_SECONDS = 300L;

    private static RestClient buildRestClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public String createPaymentUrl(ReservationDTO reservationDTO, HttpServletRequest httpRequest) {
        String currentUserId = securityUtils.getCurrentUserId();
        if (currentUserId == null) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }

        if (reservationDTO == null || reservationDTO.getId() == null || reservationDTO.getId().isBlank()) {
            log.warn("[PAYMENT][ZALOPAY] User {} gửi yêu cầu tạo thanh toán thiếu reservationId", currentUserId);
            throw new AppException(ErrorCode.RESERVATION_NOT_FOUND);
        }

        String reservationId = reservationDTO.getId();
        String lockKey = String.format(RESERVATION_LOCK_KEY_FORMAT, reservationId);

        String paymentUrl = distributedLockService.executeWithLock(
                lockKey,
                PAYMENT_LOCK_WAIT_SECONDS,
                PAYMENT_LOCK_LEASE_SECONDS,
                ErrorCode.DUPLICATE_PAYMENT_REQUEST_IN_PROGRESS,
                () -> transactionTemplate.execute(
                        status -> createPaymentInTransaction(reservationId, currentUserId)));

        if (paymentUrl == null) {
            log.error("[PAYMENT][ZALOPAY] Kết quả tạo Payment URL bị null bất thường | ReservationId={} | UserId={}",
                    reservationId, currentUserId);
            throw new AppException(ErrorCode.SYSTEM_ERROR);
        }

        return paymentUrl;
    }

    private String createPaymentInTransaction(String reservationId, String currentUserId) {
        LocalDateTime now = LocalDateTime.now();

        Reservation reservation = Optional.ofNullable(reservationRepository.findReservationByIdForUpdate(reservationId))
                .orElseThrow(() -> {
                    log.warn("[PAYMENT][ZALOPAY] User {} | Reservation {} không tìm thấy được đơn đặt.",
                            currentUserId, reservationId);
                    return new AppException(ErrorCode.RESERVATION_NOT_FOUND);
                });

        validateReservationForPayment(reservation, currentUserId, now);

        LocalDateTime reservationPayDeadline = reservation.getExpiresAt().minusSeconds(PAYMENT_EXPIRY_BUFFER_SECONDS);
        long remainingPaymentSeconds = Duration.between(now, reservationPayDeadline).getSeconds();
        if (remainingPaymentSeconds <= 0) {
            log.warn("[PAYMENT][ZALOPAY] Reservation {} đã hết hạn thanh toán (buffer {}s) | expiresAt={}",
                    reservationId, PAYMENT_EXPIRY_BUFFER_SECONDS, reservation.getExpiresAt());
            throw new AppException(ErrorCode.RESERVATION_EXPIRED);
        }

        LocalDateTime zaloPayLinkMaxExpiry = now.plusMinutes(ZALOPAY_LINK_MAX_TTL_MINUTES);
        LocalDateTime paymentExpiresAt = reservationPayDeadline.isBefore(zaloPayLinkMaxExpiry)
                ? reservationPayDeadline
                : zaloPayLinkMaxExpiry;

        if (paymentRepository.existsByReservation_IdAndStatusIn(
                reservationId,
                List.of(PaymentStatus.SUCCESS, PaymentStatus.REFUND_PENDING, PaymentStatus.REFUNDED))) {
            log.warn("[PAYMENT][ZALOPAY] Reservation {} đã có giao dịch hoàn tất/hoàn tiền, không thể tạo thanh toán.",
                    reservationId);
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE);
        }

        List<Payment> pendingPayments = paymentRepository
                .findAllByReservation_IdAndStatusInOrderByCreatedAtDesc(reservationId, List.of(PaymentStatus.PENDING));
        if (!pendingPayments.isEmpty()) {
            Payment reusablePayment = null;
            List<String> supersedeIds = new ArrayList<>();

            for (Payment pending : pendingPayments) {
                boolean canReuse = reusablePayment == null
                        && pending.getDeletedAt() == null
                        && Objects.equals(pending.getFinalAmount(), reservation.getFinalAmount())
                        && pending.getMethod() == PaymentMethod.ZALOPAY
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
                log.info("[PAYMENT][ZALOPAY] Đã chuyển {} Payment PENDING cũ sang SUPERSEDED cho Reservation {}",
                        updatedCount, reservationId);
            }

            if (reusablePayment != null) {
                log.info("[PAYMENT][ZALOPAY] Tái sử dụng Payment {} (TxnRef: {}) cho Reservation {}",
                        reusablePayment.getId(), reusablePayment.getTxnRef(), reservationId);
                return reusablePayment.getPaymentUrl();
            }
        }

        Payment payment = buildPendingPayment(reservation, now, paymentExpiresAt);
        String paymentUrl = buildPaymentUrl(payment, now);
        paymentRepository.save(payment);
        log.info("[PAYMENT][ZALOPAY] User {} | Payment {} | TxnRef {} đã được lưu",
                currentUserId, payment.getId(), payment.getTxnRef());
        return paymentUrl;
    }

    @Override
    public Map<String, String> processReturn(HttpServletRequest request) {
        Map<String, String> result = new HashMap<>();

        String appId = request.getParameter("appid");
        String appTransId = request.getParameter("apptransid");
        String pmcId = request.getParameter("pmcid");
        String bankCode = request.getParameter("bankcode");
        String amount = request.getParameter("amount");
        String discountAmount = request.getParameter("discountamount");
        String status = request.getParameter("status");
        String receivedChecksum = request.getParameter("checksum");

        String checksumInput = zaloPayUtil.buildRedirectChecksumInput(
                appId, appTransId, pmcId, bankCode, amount, discountAmount, status);
        String expectedChecksum = zaloPayUtil.hmacSHA256(zaloPayConfig.getKey2(), checksumInput);
        boolean appIdMatched = String.valueOf(parseAppId()).equals(appId);

        if (appIdMatched && zaloPayUtil.isValidMac(expectedChecksum, receivedChecksum)) {
            result.put("status", "OK");
            result.put("message",
                    ZALOPAY_SUCCESS_CODE.equals(status) ? "Thanh toán thành công" : "Giao dịch ZaloPay thất bại");
            result.put("txnRef", stringVal(appTransId));
            result.put("bankCode", !isBlank(bankCode) ? bankCode : "ZALOPAY");
            result.put("amount", stringVal(amount));
            result.put("responseCode", stringVal(status));
        } else {
            log.warn("[PAYMENT][ZALOPAY] Checksum redirect ZaloPay không hợp lệ | apptransid={} | appIdMatched={}",
                    appTransId, appIdMatched);
            result.put("status", "FAILED");
            result.put("message", "Chữ ký ZaloPay không hợp lệ");
        }
        return result;
    }

    @Override
    @Transactional
    public void processPayment(Map<String, String> result) {
        String txnRef = result.get("txnRef");
        String responseCode = result.get("responseCode");

        if (!"OK".equals(result.get("status"))) {
            log.warn("[PAYMENT][ZALOPAY] Xác thực callback ZaloPay thất bại: {}", result.get("message"));
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE, "Chữ ký giao dịch ZaloPay không hợp lệ.");
        }

        if (isBlank(txnRef)) {
            log.warn("[PAYMENT][ZALOPAY] Thiếu apptransid (txnRef) trong callback ZaloPay");
            throw new AppException(ErrorCode.PAYMENT_NOT_FOUND);
        }

        Payment payment = paymentRepository.findByTxnRef(txnRef)
                .orElseThrow(() -> {
                    log.warn("[PAYMENT][ZALOPAY] Không tìm thấy Payment với txnRef: {}", txnRef);
                    return new AppException(ErrorCode.PAYMENT_NOT_FOUND);
                });
        String paymentId = payment.getId();
        if (payment.getMethod() != null && payment.getMethod() != PaymentMethod.ZALOPAY) {
            log.warn("[PAYMENT][ZALOPAY] Giao dịch {} (TxnRef: {}) không phải phương thức ZALOPAY (method={}).",
                    paymentId, txnRef, payment.getMethod());
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE);
        }
        String reservationId = payment.getReservation() != null ? payment.getReservation().getId() : null;
        if (reservationId == null) {
            log.warn("[PAYMENT][ZALOPAY] Payment {} không gắn với Reservation nào (txnRef: {})", paymentId, txnRef);
            throw new AppException(ErrorCode.RESERVATION_NOT_FOUND);
        }
        entityManager.clear();

        Reservation reservation = Optional.ofNullable(reservationRepository.findReservationByIdForUpdate(reservationId))
                .orElseThrow(() -> {
                    log.warn("[PAYMENT][ZALOPAY] Không tìm thấy Reservation với ID: {}", reservationId);
                    return new AppException(ErrorCode.RESERVATION_NOT_FOUND);
                });

        payment = Optional.ofNullable(paymentRepository.findPaymentByIdForUpdate(paymentId))
                .orElseThrow(() -> {
                    log.warn("[PAYMENT][ZALOPAY] Không tìm thấy Payment với ID: {}", paymentId);
                    return new AppException(ErrorCode.PAYMENT_NOT_FOUND);
                });

        PaymentStatus status = payment.getStatus();
        if (isFinalizedStatus(status)) {
            log.info("[PAYMENT][ZALOPAY] Giao dịch {} (TxnRef: {}) đã xử lý trước đó (Status: {}). Bỏ qua callback trùng.",
                    payment.getId(), txnRef, status);
            return;
        }

        if (isClosedBeforeCallback(status) && !ZALOPAY_SUCCESS_CODE.equals(responseCode)) {
            log.info(
                    "[PAYMENT][ZALOPAY] Giao dịch {} (TxnRef: {}, Status: {}) nhận callback thất bại (status={}). Giữ nguyên trạng thái cũ.",
                    payment.getId(), txnRef, status, responseCode);
            return;
        }

        if (status != PaymentStatus.PENDING && !isClosedBeforeCallback(status)) {
            log.warn("[PAYMENT][ZALOPAY] Giao dịch {} có trạng thái không hỗ trợ xử lý callback (Status: {}).",
                    payment.getId(), status);
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE);
        }

        validatePaymentState(payment, result);
        updatePaymentDetails(payment, reservation, result, responseCode);
        handlePostPaymentBusiness(payment, reservation, responseCode);
    }

    private int parseAppId() {
        try {
            return Integer.parseInt(zaloPayConfig.getAppId().trim());
        } catch (NumberFormatException e) {
            log.error("[PAYMENT][ZALOPAY] zalopay.app-id không hợp lệ: {}", zaloPayConfig.getAppId());
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE, "Cấu hình ZaloPay app_id không hợp lệ.");
        }
    }

    private String buildPaymentUrl(Payment payment, LocalDateTime now) {
        int appId = parseAppId();
        String appTransId = zaloPayUtil.generateAppTransId(now);
        String appUser = payment.getUser() != null ? payment.getUser().getId() : "guest";
        long amount = payment.getFinalAmount();
        long appTime = System.currentTimeMillis();
        String item = "[]";
        String embedData = buildEmbedData();

        String macInput = zaloPayUtil.buildCreateMacInput(
                appId, appTransId, appUser, amount, appTime, embedData, item);
        String mac = zaloPayUtil.hmacSHA256(zaloPayConfig.getKey1(), macInput);

        long remainingSeconds = Duration.between(now, payment.getExpiresAt()).getSeconds();
        long expireDurationSeconds = Math.max(ZALOPAY_MIN_EXPIRE_SECONDS, remainingSeconds);

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("app_id", appId);
        requestBody.put("app_user", appUser);
        requestBody.put("app_time", appTime);
        requestBody.put("amount", amount);
        requestBody.put("app_trans_id", appTransId);
        requestBody.put("embed_data", embedData);
        requestBody.put("item", item);
        requestBody.put("description", "Thanh toan don hang #" + appTransId);
        requestBody.put("bank_code", "");
        requestBody.put("expire_duration_seconds", expireDurationSeconds);
        requestBody.put("mac", mac);

        Map<String, Object> response;
        try {
            response = restClient.post()
                    .uri(zaloPayConfig.getEndpoint())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
        } catch (Exception e) {
            log.error("[PAYMENT][ZALOPAY] Lỗi gọi API tạo đơn ZaloPay (appTransId={}): {}", appTransId, e.getMessage());
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE, "Không thể kết nối cổng thanh toán ZaloPay.");
        }

        if (response == null) {
            log.error("[PAYMENT][ZALOPAY] Phản hồi từ ZaloPay rỗng (appTransId={})", appTransId);
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE, "Không nhận được phản hồi từ ZaloPay.");
        }

        String returnCode = stringVal(response.get("return_code"));
        String orderUrl = stringVal(response.get("order_url"));
        String subReturnMessage = stringVal(response.get("sub_return_message"));
        String returnMessage = stringVal(response.get("return_message"));

        if (!ZALOPAY_SUCCESS_CODE.equals(returnCode) || isBlank(orderUrl)) {
            log.warn("[PAYMENT][ZALOPAY] ZaloPay từ chối tạo đơn | appTransId={} | returnCode={} | msg={} | subMsg={}",
                    appTransId, returnCode, returnMessage, subReturnMessage);
            String detailMsg = !isBlank(subReturnMessage) ? subReturnMessage : returnMessage;
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE,
                    !isBlank(detailMsg) ? "Lỗi từ ZaloPay: " + detailMsg
                            : "Không thể tạo liên kết thanh toán ZaloPay.");
        }

        payment.setTxnRef(appTransId);
        payment.setPaymentUrl(orderUrl);
        return orderUrl;
    }

    private String buildEmbedData() {
        Map<String, Object> embedMap = new LinkedHashMap<>();
        if (!isBlank(zaloPayConfig.getPreferredPaymentMethod())) {
            List<String> preferredMethods = Arrays.stream(zaloPayConfig.getPreferredPaymentMethod().split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
            if (!preferredMethods.isEmpty()) {
                embedMap.put("preferred_payment_method", preferredMethods);
            }
        }
        embedMap.put("redirecturl", zaloPayConfig.getRedirectUrl());
        try {
            return objectMapper.writeValueAsString(embedMap);
        } catch (IOException e) {
            throw new AppException(ErrorCode.SYSTEM_ERROR, "Không thể tạo embed_data cho ZaloPay.");
        }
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

    private void validatePaymentState(Payment payment, Map<String, String> result) {
        boolean isPending = payment.getStatus() == PaymentStatus.PENDING;
        boolean isClosedWithSuccess = isClosedBeforeCallback(payment.getStatus())
                && ZALOPAY_SUCCESS_CODE.equals(result.get("responseCode"));
        if (!isPending && !isClosedWithSuccess) {
            log.info("[PAYMENT][ZALOPAY] Giao dịch {} không hợp lệ để xử lý callback (Status: {}).",
                    payment.getId(), payment.getStatus());
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE);
        }

        String amountStr = result.get("amount");
        long zaloAmount;
        try {
            if (isBlank(amountStr)) {
                throw new AppException(ErrorCode.INVALID_AMOUNT);
            }
            zaloAmount = Long.parseLong(amountStr);
        } catch (NumberFormatException e) {
            log.warn("[PAYMENT][ZALOPAY] Định dạng amount từ ZaloPay không hợp lệ: {}", amountStr);
            throw new AppException(ErrorCode.INVALID_AMOUNT);
        }

        if (!Objects.equals(payment.getFinalAmount(), zaloAmount)) {
            log.warn("[PAYMENT][ZALOPAY] Sai lệch số tiền thanh toán. DB: {}, ZaloPay: {}",
                    payment.getFinalAmount(), zaloAmount);
            throw new AppException(ErrorCode.INVALID_AMOUNT);
        }
    }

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
        if (ZALOPAY_SUCCESS_CODE.equals(responseCode)) {
            newStatus = PaymentStatus.SUCCESS;
            if (isClosedPayment || isAmountMismatch || isReservationInvalidForFulfillment) {
                newStatus = PaymentStatus.REFUND_PENDING;
                log.warn(
                        "[PAYMENT][ZALOPAY] Giao dịch {} (ZpTransId: {}, oldStatus={}) thành công nhưng không thể xuất vé cho Reservation {} (status={}, deletedAt={}, paymentAmount={}, reservationAmount={}). Chuyển Payment sang REFUND_PENDING.",
                        payment.getId(), result.get("transactionNo"), payment.getStatus(), reservation.getId(),
                        reservation.getStatus(), reservation.getDeletedAt(),
                        payment.getFinalAmount(), reservation.getFinalAmount());
            }
        }

        String txnRef = result.get("txnRef");
        if (!isBlank(txnRef)) {
            payment.setTxnRef(txnRef);
        }
        payment.setStatus(newStatus);
        payment.setBankCode(result.get("bankCode"));
        payment.setMethod(PaymentMethod.ZALOPAY);
        payment.setResponseCode(responseCode);
        payment.setUpdatedAt(now);
        payment.setUpdatedBy(payment.getUser() != null ? payment.getUser().getId() : "zalopay-callback");

        if (ZALOPAY_SUCCESS_CODE.equals(responseCode)) {
            payment.setPaidAt(now);
        }

        paymentRepository.save(payment);
    }

    private void handlePostPaymentBusiness(Payment payment, Reservation reservation, String responseCode) {
        User user = reservation.getUser();
        Show show = reservation.getShow();
        Event event = show != null ? show.getEvent() : null;
        String resId = reservation.getId();
        LocalDateTime now = LocalDateTime.now();

        Map<String, String> socketData = new HashMap<>();
        socketData.put("reservationId", resId);

        if (ZALOPAY_SUCCESS_CODE.equals(responseCode)) {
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
                        "[PAYMENT][ZALOPAY] Giao dịch {} thành công nhưng chuyển REFUND_PENDING cho đơn hàng {} (status={}). Không tiến hành xuất vé.",
                        payment.getId(), resId, reservation.getStatus());
            } else {
                if (user != null && event != null) {
                    eventInteractionService.addInteraction(event.getId(), user.getId(), InteractionType.REGISTER);
                }
                reservation.setStatus(ReservationStatus.PAID);
                reservation.setUpdatedAt(now);
                reservationRepository.save(reservation);
                reservationTimeoutScheduleService.remove(resId);

                List<TicketSummaryDTO> tickets = ticketService.generateTickets(resId);
                ticketEmailProducer.sendReservationTickets(user, tickets);

                if (show != null && user != null) {
                    ticketQueueService.leaveQueue(show.getId(), user.getId());
                }

                socketData.put("status", "SUCCESS");
                socketData.put("message", "Thanh toán thành công");
            }
        } else {
            if (reservation.getStatus() == ReservationStatus.PAID) {
                log.info(
                        "[PAYMENT][ZALOPAY] Reservation {} đã PAID trước đó, bỏ qua bắn WebSocket FAILED cho Payment {} thất bại.",
                        resId, payment.getId());
                return;
            }
            socketData.put("status", "FAILED");
            socketData.put("message", "Giao dịch ZaloPay thất bại");
        }

        messagingTemplate.convertAndSend("/topic/reservations/" + resId + "/payment-response", socketData);
    }

    private void validateReservationForPayment(Reservation reservation, String currentUserId, LocalDateTime now) {
        String resId = reservation.getId();

        if (reservation.getDeletedAt() != null) {
            log.warn("[PAYMENT][ZALOPAY] User {} | Reservation {} đã bị xóa.", currentUserId, resId);
            throw new AppException(ErrorCode.RESERVATION_NOT_FOUND);
        }

        if (reservation.getUser() == null || !currentUserId.equals(reservation.getUser().getId())) {
            log.warn("[PAYMENT][ZALOPAY] User {} cố tình tạo thanh toán cho đơn của User {}",
                    currentUserId,
                    reservation.getUser() != null ? reservation.getUser().getId() : null);
            throw new AppException(ErrorCode.ACCESS_DENIED);
        }

        if (reservation.getExpiresAt() == null) {
            log.warn("[PAYMENT][ZALOPAY] Reservation {} không có thời gian hết hạn thanh toán (status={}).",
                    resId, reservation.getStatus());
            throw new AppException(ErrorCode.RESERVATION_NOT_PAYABLE);
        }

        if (now.isAfter(reservation.getExpiresAt())) {
            log.warn("[PAYMENT][ZALOPAY] Đơn hàng {} đã hết hạn lúc {}", resId, reservation.getExpiresAt());
            throw new AppException(ErrorCode.RESERVATION_EXPIRED);
        }

        if (reservation.getStatus() != ReservationStatus.PENDING) {
            log.warn("[PAYMENT][ZALOPAY] Đơn hàng {} có trạng thái {}, kỳ vọng PENDING", resId,
                    reservation.getStatus());
            throw new AppException(ErrorCode.RESERVATION_NOT_PAYABLE);
        }

        if (reservation.getItems() == null || reservation.getItems().isEmpty()) {
            log.warn("[PAYMENT][ZALOPAY] Đơn hàng {} không có sản phẩm vé", resId);
            throw new AppException(ErrorCode.RESERVATION_HAS_NO_ITEMS);
        }

        if (reservation.getFinalAmount() == null || reservation.getFinalAmount() <= 0) {
            log.warn("[PAYMENT][ZALOPAY] Đơn hàng {} có số tiền cuối không hợp lệ: {}", resId,
                    reservation.getFinalAmount());
            throw new AppException(ErrorCode.INVALID_AMOUNT);
        }
    }

    private Payment buildPendingPayment(Reservation reservation, LocalDateTime now, LocalDateTime paymentExpiresAt) {
        User user = reservation.getUser();
        Payment newPayment = new Payment();
        newPayment.setTotalAmount(reservation.getTotalAmount());
        newPayment.setDiscountAmount(reservation.getDiscountAmount());
        newPayment.setFinalAmount(reservation.getFinalAmount());
        newPayment.setStatus(PaymentStatus.PENDING);
        newPayment.setMethod(PaymentMethod.ZALOPAY);
        newPayment.setExpiresAt(paymentExpiresAt);
        newPayment.setReservation(reservation);
        newPayment.setUser(user);

        newPayment.setCreatedAt(now);
        newPayment.setCreatedBy(user.getId());
        newPayment.setUpdatedAt(now);
        newPayment.setUpdatedBy(user.getId());
        return newPayment;
    }

    private String stringVal(Object value) {
        return value != null ? String.valueOf(value) : "";
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
