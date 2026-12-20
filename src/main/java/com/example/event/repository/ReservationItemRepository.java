package com.example.event.repository;

import com.example.event.entity.ReservationItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface ReservationItemRepository extends JpaRepository<ReservationItem, String> {

    @Query("""
                select ri from ReservationItem ri
                left join fetch ri.ticketType
                where ri.reservation.id in :reservationIds
                order by ri.createdAt asc
            """)
    List<ReservationItem> findAllByReservationIdsWithTicketType(
            @Param("reservationIds") Collection<String> reservationIds);
}
