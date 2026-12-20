package com.example.event.mapper;

import com.example.event.dto.PaymentSummaryDTO;
import com.example.event.entity.Payment;
import org.springframework.stereotype.Component;

@Component
public class PaymentMapper {

    public PaymentSummaryDTO toSummaryDto(Payment payment) {
        if (payment == null) {
            return null;
        }
        return PaymentSummaryDTO.builder()
                .id(payment.getId())
                .method(payment.getMethod())
                .status(payment.getStatus())
                .finalAmount(payment.getFinalAmount())
                .bankCode(payment.getBankCode())
                .transactionNo(payment.getTransactionNo())
                .txnRef(payment.getTxnRef())
                .responseCode(payment.getResponseCode())
                .paidAt(payment.getPaidAt())
                .createdAt(payment.getCreatedAt())
                .build();
    }
}
