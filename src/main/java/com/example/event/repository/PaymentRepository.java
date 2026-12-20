package com.example.event.repository;

import com.example.event.constant.PaymentStatus;
import com.example.event.entity.Payment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, String> {
    List<Payment> findAllByReservation_IdOrderByCreatedAtDesc(String reservationId);

    List<Payment> findAllByReservation_IdAndStatusInOrderByCreatedAtDesc(String reservationId, Collection<PaymentStatus> statuses);

    List<Payment> findAllByReservation_IdInOrderByCreatedAtDesc(Collection<String> reservationIds);

    Optional<Payment> findFirstByReservation_IdOrderByCreatedAtDesc(String reservationId);

    Optional<Payment> findFirstByReservation_IdAndStatusOrderByCreatedAtDesc(String reservationId, PaymentStatus status);

    boolean existsByReservation_IdAndStatusIn(String reservationId, Collection<PaymentStatus> statuses);
    
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id")
    Payment findPaymentByIdForUpdate(@Param("id") String id);

    Optional<Payment> findByTxnRef(String txnRef);

    Payment findPaymentById(String id);

    @Modifying
    @Query("""
            update Payment p
            set p.status = com.example.event.constant.PaymentStatus.SUPERSEDED,
                p.updatedAt = :now,
                p.updatedBy = :updatedBy
            where p.id in :ids
              and p.status = com.example.event.constant.PaymentStatus.PENDING
            """)
    int markPendingAsSupersededByIds(
            @Param("ids") Collection<String> ids,
            @Param("now") LocalDateTime now,
            @Param("updatedBy") String updatedBy);

    @Modifying
    @Query("""
            update Payment p
            set p.status = :newStatus,
                p.updatedAt = :now,
                p.updatedBy = :updatedBy
            where p.reservation.id = :reservationId
              and p.status = com.example.event.constant.PaymentStatus.PENDING
            """)
    int closePendingPaymentsByReservationId(
            @Param("reservationId") String reservationId,
            @Param("newStatus") PaymentStatus newStatus,
            @Param("now") LocalDateTime now,
            @Param("updatedBy") String updatedBy);
}
