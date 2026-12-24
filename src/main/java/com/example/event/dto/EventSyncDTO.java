package com.example.event.dto;

import com.example.event.constant.EventStatus;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * DTO chứa các thuộc tính cần thiết để đồng bộ Event sang Qdrant
 * và kiểm tra version/trạng thái ở phía Consumer.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class EventSyncDTO {

    private String eventId;
    private String action;
    private Long version;
    private EventStatus status;
    private boolean deleted;

    private String name;
    private String descriptionText;
    private String location;
    private String address;
    private String organizerName;
    private Long minPrice;
    private LocalDateTime startTime;
    private LocalDateTime endTime;

    private String provinceId;
    private String provinceName;
    private String categoryId;
    private String categoryName;
    private String posterId;
    private String posterUrl;
}
