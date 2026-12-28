package com.example.event.validation;

import com.example.event.constant.SeatMapType;
import com.example.event.dto.request.CreateShowReq;
import com.example.event.dto.request.UpdateShowReq;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;

@Component
@RequiredArgsConstructor
public class ShowValidator {

    private final TicketTypeValidator ticketTypeValidator;
    private final TicketTierValidator ticketTierValidator;

    public Map<String, String> validate(List<CreateShowReq> shows) {
        if (shows == null || shows.isEmpty()) {
            return new HashMap<>();
        }

        Map<String, String> details = new HashMap<>();
        Map<Integer, Set<String>> showOverlapMap = new HashMap<>();

        for (int i = 0; i < shows.size(); i++) {
            CreateShowReq currentShow = shows.get(i);
            String showPrefix = "shows[" + i + "].";

            validateShowCoreFields(
                    currentShow.getMinOrder(),
                    currentShow.getMaxOrder(),
                    currentShow.getStartTime(),
                    currentShow.getEndTime(),
                    currentShow.getSeatMapType(),
                    currentShow.getSeatMapSvg(),
                    showPrefix,
                    details);

            ticketTypeValidator.validateBatchForCreate(
                    currentShow.getTicketTypes(),
                    currentShow.getSeatMapType(),
                    currentShow.getStartTime(),
                    "shows[" + i + "].ticketTypes",
                    details);

            for (int j = i + 1; j < shows.size(); j++) {
                CreateShowReq otherShow = shows.get(j);
                if (ticketTierValidator.isTimeOverlap(
                        currentShow.getStartTime(), currentShow.getEndTime(),
                        otherShow.getStartTime(), otherShow.getEndTime())) {
                    showOverlapMap.computeIfAbsent(i, k -> new HashSet<>()).add("Suất " + (j + 1));
                    showOverlapMap.computeIfAbsent(j, k -> new HashSet<>()).add("Suất " + (i + 1));
                }
            }
        }

        showOverlapMap.forEach((index, conflicts) -> details.put(
                "shows[" + index + "].startTime",
                "Thời gian bị trùng với: " + String.join(", ", conflicts)));

        return details;
    }

    public Map<String, String> validateShowForCreate(CreateShowReq show) {
        if (show == null) {
            return new HashMap<>();
        }
        Map<String, String> details = new HashMap<>();
        validateShowCoreFields(
                show.getMinOrder(),
                show.getMaxOrder(),
                show.getStartTime(),
                show.getEndTime(),
                show.getSeatMapType(),
                show.getSeatMapSvg(),
                "",
                details);
        ticketTypeValidator.validateBatchForCreate(
                show.getTicketTypes(),
                show.getSeatMapType(),
                show.getStartTime(),
                "ticketTypes",
                details);
        return details;
    }

    public Map<String, String> validateShowForUpdate(UpdateShowReq show) {
        if (show == null) {
            return new HashMap<>();
        }
        Map<String, String> details = new HashMap<>();
        validateShowCoreFields(
                show.getMinOrder(),
                show.getMaxOrder(),
                show.getStartTime(),
                show.getEndTime(),
                show.getSeatMapType(),
                show.getSeatMapSvg(),
                "",
                details);
        return details;
    }

    private void validateShowCoreFields(Integer minOrder, Integer maxOrder,
            LocalDateTime startTime, LocalDateTime endTime,
            SeatMapType seatMapType, String seatMapSvg,
            String keyPrefix, Map<String, String> details) {
        if (minOrder != null && maxOrder != null && minOrder > maxOrder) {
            details.put(keyPrefix + "maxOrder", "Số lượng tối đa không được nhỏ hơn tối thiểu");
        }

        if (startTime != null && endTime != null && !endTime.isAfter(startTime)) {
            details.put(keyPrefix + "endTime", "Thời gian kết thúc phải sau thời gian bắt đầu");
        }

        List<SeatMapType> typesRequireSvg = Arrays.asList(SeatMapType.SECTION_ONLY, SeatMapType.SECTION_WITH_SEATS);
        if (typesRequireSvg.contains(seatMapType)) {
            if (seatMapSvg == null || seatMapSvg.trim().isEmpty()) {
                details.put(keyPrefix + "seatMapSvg", "Vui lòng cấu hình sơ đồ ghế cho loại hình này");
            }
        }
    }
}
