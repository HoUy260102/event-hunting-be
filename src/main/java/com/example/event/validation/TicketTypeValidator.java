package com.example.event.validation;

import com.example.event.constant.SeatMapType;
import com.example.event.constant.SeatingType;
import com.example.event.dto.request.CreateTicketTypeReq;
import com.example.event.dto.request.UpdateTicketTypeReq;
import com.example.event.entity.Show;
import com.example.event.entity.TicketType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;

@Component
@RequiredArgsConstructor
public class TicketTypeValidator {

    private final TicketTierValidator ticketTierValidator;

    public Map<String, String> validateForCreate(CreateTicketTypeReq req, Show show, List<TicketType> existingTypes) {
        Map<String, String> details = new HashMap<>();
        validateSingle(
                req.getName(),
                req.getSectionId(),
                req.getSeatingType(),
                req.getSeatMapSvg(),
                req.getSeats() == null ? 0 : req.getSeats().size(),
                null,
                show,
                existingTypes,
                details);
        ticketTierValidator.validateBatchForCreate(req.getTicketTiers(), show.getStartTime(), "ticketTiers", details);
        return details;
    }

    public Map<String, String> validateForUpdate(UpdateTicketTypeReq req, Show show,
            TicketType currentType, List<TicketType> existingTypes) {
        Map<String, String> details = new HashMap<>();
        validateSingle(
                req.getName(),
                req.getSectionId(),
                req.getSeatingType(),
                req.getSeatMapSvg(),
                req.getSeats() == null ? 0 : req.getSeats().size(),
                currentType.getId(),
                show,
                existingTypes,
                details);
        return details;
    }

    public void validateBatchForCreate(List<CreateTicketTypeReq> ticketTypes, SeatMapType seatMapType,
            LocalDateTime showStartTime, String pathPrefix, Map<String, String> details) {
        if (ticketTypes == null) {
            return;
        }
        Set<String> ticketTypeNames = new HashSet<>();
        Set<String> ticketTypeSectionIds = new HashSet<>();
        List<SeatMapType> typesRequireSvg = Arrays.asList(SeatMapType.SECTION_ONLY, SeatMapType.SECTION_WITH_SEATS);

        for (int tIdx = 0; tIdx < ticketTypes.size(); tIdx++) {
            CreateTicketTypeReq ticketType = ticketTypes.get(tIdx);
            String ticketPath = pathPrefix + "[" + tIdx + "]";

            if (ticketType.getName() != null) {
                if (ticketTypeNames.contains(ticketType.getName().trim())) {
                    details.put(ticketPath + ".name", "Tên loại vé đã tồn tại trong suất diễn này");
                } else {
                    ticketTypeNames.add(ticketType.getName().trim());
                }
            }

            if (typesRequireSvg.contains(seatMapType)) {
                if (ticketType.getSectionId() == null || ticketType.getSectionId().trim().isEmpty()) {
                    details.put(ticketPath + ".sectionId", "Vui lòng chọn khu vực trên sơ đồ");
                }
            }

            if (ticketType.getSectionId() != null && !ticketType.getSectionId().trim().isEmpty()) {
                if (ticketTypeSectionIds.contains(ticketType.getSectionId().trim())) {
                    details.put(ticketPath + ".sectionId", "sectionId này bị trùng");
                } else {
                    ticketTypeSectionIds.add(ticketType.getSectionId().trim());
                }
            }

            ticketTierValidator.validateBatchForCreate(
                    ticketType.getTicketTiers(),
                    showStartTime,
                    ticketPath + ".ticketTiers",
                    details);
        }
    }

    private void validateSingle(String name, String sectionId, SeatingType seatingType,
            String seatMapSvg, int seatCount, String excludeId, Show show,
            List<TicketType> existingTypes, Map<String, String> details) {
        if (name != null && existingTypes != null) {
            boolean duplicateName = existingTypes.stream()
                    .filter(t -> excludeId == null || !Objects.equals(t.getId(), excludeId))
                    .anyMatch(t -> t.getName() != null && t.getName().trim().equals(name.trim()));
            if (duplicateName) {
                details.put("name", "Tên loại vé đã tồn tại trong suất diễn này");
            }
        }

        List<SeatMapType> typesRequireSvg = Arrays.asList(SeatMapType.SECTION_ONLY, SeatMapType.SECTION_WITH_SEATS);
        if (typesRequireSvg.contains(show.getSeatMapType())) {
            if (sectionId == null || sectionId.trim().isEmpty()) {
                details.put("sectionId", "Vui lòng chọn khu vực trên sơ đồ");
            } else if (existingTypes != null) {
                boolean duplicateSection = existingTypes.stream()
                        .filter(t -> excludeId == null || !Objects.equals(t.getId(), excludeId))
                        .anyMatch(t -> t.getSectionId() != null && t.getSectionId().trim().equals(sectionId.trim()));
                if (duplicateSection) {
                    details.put("sectionId", "sectionId này bị trùng");
                }
            }
        }

        if (show.getSeatMapType() == SeatMapType.SECTION_WITH_SEATS && seatingType == SeatingType.SEATED) {
            if (seatMapSvg == null || seatMapSvg.trim().isEmpty()) {
                details.put("seatMapSvg", "Vui lòng tải sơ đồ ghế chi tiết cho khu vực này");
            }
            if (seatCount == 0) {
                details.put("seats", "Vui lòng cấu hình danh sách ghế cho khu vực này");
            }
        }
    }
}
