package com.example.event.dto;

import com.example.event.constant.PaymentMethod;
import com.example.event.constant.PaymentStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class PaymentSummaryDTO {
    private String id;
    private PaymentMethod method;
    private PaymentStatus status;
    private Long finalAmount;
    private String bankCode;
    private String transactionNo;
    private String txnRef;
    private String responseCode;
    private LocalDateTime paidAt;
    private LocalDateTime createdAt;
}
