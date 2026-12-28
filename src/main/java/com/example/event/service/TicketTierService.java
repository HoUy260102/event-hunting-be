package com.example.event.service;

import com.example.event.dto.TicketTierDTO;
import com.example.event.dto.request.CreateTicketTierReq;
import com.example.event.dto.request.UpdateTicketTierReq;
import com.example.event.entity.TicketTier;
import com.example.event.entity.TicketType;

import java.util.List;

public interface TicketTierService {
    List<TicketTier> createTicketTiers(List<CreateTicketTierReq> ticketTiersReq,
                           TicketType ticketType,
                           String creatorId);

    TicketTierDTO createTicketTier(String ticketTypeId, CreateTicketTierReq req);

    TicketTierDTO updateTicketTier(String tierId, UpdateTicketTierReq req);

    void deleteTicketTier(String tierId);
}
