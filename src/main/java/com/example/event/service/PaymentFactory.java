package com.example.event.service;

import com.example.event.constant.ErrorCode;
import com.example.event.constant.PaymentMethod;
import com.example.event.exception.AppException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Factory cung cấp {@link PaymentService} tương ứng với {@link PaymentMethod}
 * thông qua cơ chế Map injection của Spring (key là tên bean của từng cổng thanh toán).
 */
@Component
@RequiredArgsConstructor
public class PaymentFactory {
    private final Map<String, PaymentService> paymentServices;

    public PaymentService getPaymentService(PaymentMethod method) {
        if (method == null) {
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE, "Phương thức thanh toán không được để trống.");
        }
        PaymentService paymentService = paymentServices.get(method.name());
        if (paymentService == null) {
            throw new AppException(ErrorCode.PAYMENT_NOT_AVAILABLE,
                    "Phương thức thanh toán chưa được hỗ trợ: " + method);
        }
        return paymentService;
    }
}
