package com.example.event.service;

import com.example.event.dto.SeatDTO;
import com.example.event.dto.TicketTypeDTO;
import com.example.event.dto.TicketTypeSelectionDTO;
import com.example.event.dto.request.CreateTicketTypeReq;
import com.example.event.dto.request.UpdateTicketTypeReq;
import com.example.event.entity.Show;
import com.example.event.entity.TicketType;

import java.util.List;

public interface TicketTypeService {
    List<TicketType> createTicketTypes(List<CreateTicketTypeReq> ticketTypesReq,
                           Show show,
                           String creatorId);

    TicketTypeDTO createTicketType(String showId, CreateTicketTypeReq req);

    TicketTypeDTO updateTicketType(String ticketTypeId, UpdateTicketTypeReq req);

    void deleteTicketType(String ticketTypeId);

    List<TicketTypeSelectionDTO> findTicketTypeSelectionByShowId(String showId);
    List<SeatDTO> findSeatsByTicketTypeId(String ticketTypeId);
}
