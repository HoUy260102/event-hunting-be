package com.example.event.controller;

import com.example.event.dto.TicketTierDTO;
import com.example.event.dto.request.UpdateTicketTierReq;
import com.example.event.dto.response.ApiResponse;
import com.example.event.service.TicketTierService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/ticket-tiers")
@RequiredArgsConstructor
public class TicketTierController {

    private final TicketTierService ticketTierService;

    @PutMapping("/{tierId}")
    public ResponseEntity<?> updateTicketTier(
            @Valid @RequestBody UpdateTicketTierReq req,
            @PathVariable String tierId) {
        TicketTierDTO ticketTierDTO = ticketTierService.updateTicketTier(tierId, req);
        ApiResponse response = ApiResponse.builder()
                .status(HttpStatus.OK.value())
                .data(ticketTierDTO)
                .message("Thành công.")
                .build();
        return ResponseEntity.status(HttpStatus.OK).body(response);
    }

    @DeleteMapping("/{tierId}")
    public ResponseEntity<?> deleteTicketTier(@PathVariable String tierId) {
        ticketTierService.deleteTicketTier(tierId);
        ApiResponse response = ApiResponse.builder()
                .status(HttpStatus.OK.value())
                .message("Thành công.")
                .build();
        return ResponseEntity.status(HttpStatus.OK).body(response);
    }
}
