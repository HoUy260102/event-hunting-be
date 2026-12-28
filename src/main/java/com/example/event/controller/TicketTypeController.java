package com.example.event.controller;

import com.example.event.dto.TicketTierDTO;
import com.example.event.dto.TicketTypeDTO;
import com.example.event.dto.request.CreateTicketTierReq;
import com.example.event.dto.request.UpdateTicketTypeReq;
import com.example.event.dto.response.ApiResponse;
import com.example.event.service.TicketTierService;
import com.example.event.service.TicketTypeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/ticket-types")
@RequiredArgsConstructor
public class TicketTypeController {

    private final TicketTypeService ticketTypeService;
    private final TicketTierService ticketTierService;

    @PutMapping("/{ticketTypeId}")
    public ResponseEntity<?> updateTicketType(
            @Valid @RequestBody UpdateTicketTypeReq req,
            @PathVariable String ticketTypeId) {
        TicketTypeDTO ticketTypeDTO = ticketTypeService.updateTicketType(ticketTypeId, req);
        ApiResponse response = ApiResponse.builder()
                .status(HttpStatus.OK.value())
                .data(ticketTypeDTO)
                .message("Thành công.")
                .build();
        return ResponseEntity.status(HttpStatus.OK).body(response);
    }

    @DeleteMapping("/{ticketTypeId}")
    public ResponseEntity<?> deleteTicketType(@PathVariable String ticketTypeId) {
        ticketTypeService.deleteTicketType(ticketTypeId);
        ApiResponse response = ApiResponse.builder()
                .status(HttpStatus.OK.value())
                .message("Thành công.")
                .build();
        return ResponseEntity.status(HttpStatus.OK).body(response);
    }

    @PostMapping("/{ticketTypeId}/tiers")
    public ResponseEntity<?> createTicketTier(
            @Valid @RequestBody CreateTicketTierReq req,
            @PathVariable String ticketTypeId) {
        TicketTierDTO ticketTierDTO = ticketTierService.createTicketTier(ticketTypeId, req);
        ApiResponse response = ApiResponse.builder()
                .status(HttpStatus.CREATED.value())
                .data(ticketTierDTO)
                .message("Thành công.")
                .build();
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
