package com.example.event.entity;

import com.example.event.config.jpa.UlidID;
import com.example.event.constant.PaymentMethod;
import com.example.event.constant.PaymentStatus;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Entity
public class Payment {
    @Id
    @UlidID
    private String id;
    private Long totalAmount;
    private Long discountAmount = 0L;
    private Long finalAmount;
    @Enumerated(EnumType.STRING)
    private PaymentStatus status;

    @Enumerated(EnumType.STRING)
    private PaymentMethod method;

    private LocalDateTime expiresAt;
    private LocalDateTime paidAt;
    private String bankCode;
    private String transactionNo;
    private String responseCode;

    @Column(length = 100, unique = true)
    private String txnRef;

    @Column(length = 14)
    private String vnpCreateDate;

    @Column(name = "payment_url", columnDefinition = "TEXT")
    private String paymentUrl;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reservation_id", nullable = false)
    private Reservation reservation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    private LocalDateTime createdAt;
    private String createdBy;
    private LocalDateTime updatedAt;
    private String updatedBy;
    private LocalDateTime deletedAt;
    private String deletedBy;
}
