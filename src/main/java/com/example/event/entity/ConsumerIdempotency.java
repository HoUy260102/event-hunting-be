package com.example.event.entity;

import com.example.event.config.jpa.UlidID;
import com.example.event.constant.IdempotencyStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Entity
@Table(
        name = "consumer_idempotency",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_consumer_idempotency",
                        columnNames = {"consumer_group", "idempotency_key"}
                )
        },
        indexes = {
                @Index(name = "idx_idempotency_expires", columnList = "expires_at")
        }
)
public class ConsumerIdempotency {

    @Id
    @UlidID
    @Column(length = 26, nullable = false, updatable = false)
    private String id;

    @Column(name = "consumer_group", nullable = false, length = 64)
    private String consumerGroup;

    @Column(name = "idempotency_key", nullable = false, length = 320)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private IdempotencyStatus status;

    @Column(name = "lock_token", length = 36)
    private String lockToken;

    @Column(name = "locked_until", nullable = false)
    private LocalDateTime lockedUntil;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @PrePersist
    public void prePersist() {
        LocalDateTime now = LocalDateTime.now();
        if (this.status == null) {
            this.status = IdempotencyStatus.PROCESSING;
        }
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        if (this.updatedAt == null) {
            this.updatedAt = now;
        }
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}
