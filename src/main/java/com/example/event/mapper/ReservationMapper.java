package com.example.event.mapper;

import com.example.event.dto.ReservationDTO;
import com.example.event.dto.ReservationDetailDTO;
import com.example.event.dto.ReservationItemDTO;
import com.example.event.dto.ReservationSummaryDTO;
import com.example.event.entity.Event;
import com.example.event.entity.Payment;
import com.example.event.entity.Reservation;
import com.example.event.entity.ReservationItem;
import com.example.event.entity.Show;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.modelmapper.ModelMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class ReservationMapper {
    private final ModelMapper modelMapper;
    private final ReservationItemMapper reservationItemMapper;
    private final PaymentMapper paymentMapper;

    public ReservationDTO toDto(Reservation reservation) {
        ReservationDTO reservationDTO = modelMapper.map(reservation, ReservationDTO.class);
        reservationDTO.setEventId(reservation.getEvent() != null ? reservation.getEvent().getId() : null);
        reservationDTO.setShowId(reservation.getShow() != null ? reservation.getShow().getId() : null);
        reservationDTO.setUserId(reservation.getUser() != null ? reservation.getUser().getId() : null);
        reservationDTO.setVoucherId(reservation.getVoucher() != null ? reservation.getVoucher().getId() : null);
        reservationDTO.setDiscountAmount(reservation.getDiscountAmount() != null ? reservation.getDiscountAmount() : 0L);
        reservationDTO.setFinalAmount(reservation.getFinalAmount() != null ? reservation.getFinalAmount() : reservation.getTotalAmount());
        reservationDTO.setItems(reservation.getItems()
                .stream()
                .map(reservationItemMapper::toDto)
                .collect(Collectors.toList()));
        return reservationDTO;
    }

    public ReservationDetailDTO toDetailDto(Reservation reservation) {
        List<ReservationItem> initializedItems = Hibernate.isInitialized(reservation.getItems())
                ? reservation.getItems()
                : Collections.emptyList();
        return toDetailDto(reservation, initializedItems);
    }

    public ReservationDetailDTO toDetailDto(Reservation reservation, List<ReservationItem> items) {
        ReservationDetailDTO reservationDTO = modelMapper.map(reservation, ReservationDetailDTO.class);
        Show show = reservation.getShow();
        Event event = reservation.getEvent();
        reservationDTO.setShowId(show.getId());
        reservationDTO.setEventId(event.getId());
        reservationDTO.setUserId(reservation.getUser().getId());
        reservationDTO.setShowStartTime(show.getStartTime());
        reservationDTO.setShowEndTime(show.getEndTime());
        reservationDTO.setEventName(event.getName());
        reservationDTO.setEventLocation(event.getLocation());
        reservationDTO.setTotalAmount(reservation.getTotalAmount());
        reservationDTO.setDiscountAmount(reservation.getDiscountAmount());
        reservationDTO.setFinalAmount(reservation.getFinalAmount() != null ? reservation.getFinalAmount() : reservation.getTotalAmount());
        reservationDTO.setItems(groupReservationItems(items));
        return reservationDTO;
    }

    public ReservationSummaryDTO toSummaryDto(Reservation reservation) {
        return toSummaryDto(reservation, Collections.emptyList(), Collections.emptyList());
    }

    public ReservationSummaryDTO toSummaryDto(Reservation reservation, List<ReservationItem> items, List<Payment> payments) {
        ReservationSummaryDTO reservationDTO = modelMapper.map(reservation, ReservationSummaryDTO.class);
        Show show = reservation.getShow();
        Event event = reservation.getEvent();
        reservationDTO.setShowStartTime(show.getStartTime());
        reservationDTO.setShowEndTime(show.getEndTime());
        reservationDTO.setEventName(event.getName());
        reservationDTO.setEventLocation(event.getLocation());
        reservationDTO.setDiscountAmount(reservation.getDiscountAmount() != null ? reservation.getDiscountAmount() : 0L);
        reservationDTO.setCreatedAt(reservation.getCreatedAt());
        reservationDTO.setItems(groupReservationItems(items));
        List<Payment> safePayments = payments != null ? payments : Collections.emptyList();
        reservationDTO.setPayments(safePayments.stream()
                .map(paymentMapper::toSummaryDto)
                .collect(Collectors.toList()));
        return reservationDTO;
    }

    private List<ReservationItemDTO> groupReservationItems(List<ReservationItem> items) {
        if (items == null || items.isEmpty()) {
            return new ArrayList<>();
        }
        return items.stream()
                .collect(Collectors.groupingBy(
                        item -> item.getTicketType().getId(),
                        Collectors.collectingAndThen(
                                Collectors.toList(),
                                list -> {
                                    ReservationItem first = list.get(0);
                                    return ReservationItemDTO.builder()
                                            .ticketTypeId(first.getTicketType().getId())
                                            .ticketTypeName(first.getTicketType().getName())
                                            .quantity(list.stream().mapToInt(ReservationItem::getQuantity).sum())
                                            .totalPrice(list.stream().mapToLong(ReservationItem::getTotalPrice).sum())
                                            .discountAmount(list.stream().mapToLong(item -> item.getDiscountAmount() != null ? item.getDiscountAmount() : 0L).sum())
                                            .finalPrice(list.stream().mapToLong(item -> item.getFinalPrice() != null ? item.getFinalPrice() : 0L).sum())
                                            .unitPrice(first.getUnitPrice())
                                            .seatId(null)
                                            .seatCode(null)
                                            .seatDisplayName(null)
                                            .build();
                                }
                        )
                ))
                .values()
                .stream()
                .collect(Collectors.toList());
    }
}
