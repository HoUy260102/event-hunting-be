package com.example.event.mapper;

import com.example.event.dto.TicketTierDTO;
import com.example.event.entity.TicketTier;
import lombok.RequiredArgsConstructor;
import org.modelmapper.ModelMapper;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class TicketTierMapper {
    private final ModelMapper modelMapper;

    public TicketTierDTO toDTO(TicketTier ticketTier) {
        TicketTierDTO ticketTierDTO = modelMapper.map(ticketTier, TicketTierDTO.class);
        return ticketTierDTO;
    }
}
