package com.example.event.validation;

import com.example.event.constant.TicketTierStatus;
import com.example.event.dto.request.CreateTicketTierReq;
import com.example.event.dto.request.UpdateTicketTierReq;
import com.example.event.entity.Show;
import com.example.event.entity.TicketTier;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;

@Component
public class TicketTierValidator {

    public Map<String, String> validateForCreate(CreateTicketTierReq req, Show show, List<TicketTier> existingTiers) {
        return validateSingle(
                req.getSaleStartTime(),
                req.getSaleEndTime(),
                TicketTierStatus.ACTIVE,
                null,
                show,
                existingTiers);
    }

    public Map<String, String> validateForUpdate(UpdateTicketTierReq req, Show show,
            TicketTier currentTier, List<TicketTier> existingTiers) {
        TicketTierStatus effectiveStatus = req.getStatus() != null ? req.getStatus() : currentTier.getStatus();
        return validateSingle(
                req.getSaleStartTime(),
                req.getSaleEndTime(),
                effectiveStatus,
                currentTier.getId(),
                show,
                existingTiers);
    }

    public void validateBatchForCreate(List<CreateTicketTierReq> tiers, LocalDateTime showStartTime,
            String pathPrefix, Map<String, String> details) {
        if (tiers == null || tiers.isEmpty()) {
            return;
        }
        Map<Integer, Set<String>> tierOverlapMap = new HashMap<>();
        for (int k = 0; k < tiers.size(); k++) {
            CreateTicketTierReq currentTier = tiers.get(k);
            String tierPath = pathPrefix + "[" + k + "]";
            if (currentTier.getSaleStartTime() != null && currentTier.getSaleEndTime() != null
                    && !currentTier.getSaleEndTime().isAfter(currentTier.getSaleStartTime())) {
                details.put(tierPath + ".saleEndTime", "Thời gian kết thúc bán phải sau thời gian bắt đầu");
            }
            if (showStartTime != null && currentTier.getSaleEndTime() != null
                    && currentTier.getSaleEndTime().isAfter(showStartTime)) {
                details.put(tierPath + ".saleEndTime", "Vé phải kết thúc bán trước khi suất diễn bắt đầu");
            }
            for (int m = k + 1; m < tiers.size(); m++) {
                CreateTicketTierReq otherTier = tiers.get(m);
                if (isTimeOverlap(currentTier.getSaleStartTime(), currentTier.getSaleEndTime(),
                        otherTier.getSaleStartTime(), otherTier.getSaleEndTime())) {
                    tierOverlapMap.computeIfAbsent(k, x -> new HashSet<>()).add(otherTier.getName());
                    tierOverlapMap.computeIfAbsent(m, x -> new HashSet<>()).add(currentTier.getName());
                }
            }
        }

        tierOverlapMap.forEach((tierIdx, names) -> details.put(
                pathPrefix + "[" + tierIdx + "].saleStartTime",
                "Thời gian trùng với: " + String.join(", ", names)));
    }

    public boolean isTimeOverlap(LocalDateTime s1, LocalDateTime e1, LocalDateTime s2, LocalDateTime e2) {
        if (s1 == null || e1 == null || s2 == null || e2 == null) {
            return false;
        }
        return s1.isBefore(e2) && e1.isAfter(s2);
    }

    private Map<String, String> validateSingle(LocalDateTime saleStartTime, LocalDateTime saleEndTime,
            TicketTierStatus status, String excludeTierId, Show show, List<TicketTier> existingTiers) {
        Map<String, String> details = new HashMap<>();

        if (saleStartTime != null && saleEndTime != null && !saleEndTime.isAfter(saleStartTime)) {
            details.put("saleEndTime", "Thời gian kết thúc bán phải sau thời gian bắt đầu");
        }
        if (show.getStartTime() != null && saleEndTime != null && saleEndTime.isAfter(show.getStartTime())) {
            details.put("saleEndTime", "Vé phải kết thúc bán trước khi suất diễn bắt đầu");
        }

        if (status != TicketTierStatus.INACTIVE && existingTiers != null) {
            List<String> overlapNames = existingTiers.stream()
                    .filter(t -> t.getDeletedAt() == null && t.getStatus() != TicketTierStatus.INACTIVE)
                    .filter(t -> excludeTierId == null || !Objects.equals(t.getId(), excludeTierId))
                    .filter(t -> isTimeOverlap(saleStartTime, saleEndTime, t.getSaleStartTime(), t.getSaleEndTime()))
                    .map(TicketTier::getName)
                    .toList();
            if (!overlapNames.isEmpty()) {
                details.put("saleStartTime", "Thời gian trùng với: " + String.join(", ", overlapNames));
            }
        }
        return details;
    }
}
