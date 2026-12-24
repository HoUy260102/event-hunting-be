package com.example.event.mapper;

import com.example.event.constant.ShowStatus;
import com.example.event.dto.EventDTO;
import com.example.event.dto.EventInfoDTO;
import com.example.event.dto.EventSearchPublicDTO;
import com.example.event.dto.EventSyncDTO;
import com.example.event.dto.ShowInfoDTO;
import com.example.event.entity.Event;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.modelmapper.ModelMapper;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class EventMapper {
    private final ModelMapper modelMapper;
    private final FileMapper fileMapper;
    private final ProvinceMapper provinceMapper;
    private final CategoryMapper categoryMapper;
    private final ShowMapper showMapper;
    private final UserMapper userMapper;


    public EventDTO toDTO(Event event) {
        EventDTO eventDTO = modelMapper.map(event, EventDTO.class);
        eventDTO.setBanner(fileMapper.toDTO(event.getBanner()));
        eventDTO.setPoster(fileMapper.toDTO(event.getPoster()));
        eventDTO.setOrganizerLogo(fileMapper.toDTO(event.getOrganizerLogo()));
        eventDTO.setProvince(provinceMapper.toDTO(event.getProvince()));
        eventDTO.setCategory((event.getCategory() != null && event.getCategory().getDeletedAt() != null)
                ? null
                : categoryMapper.toDTO(event.getCategory()));
        eventDTO.setUserId(event.getUser() != null ? event.getUser().getId() : null);
        if (event.getUser() != null && Hibernate.isInitialized(event.getUser())) {
            eventDTO.setUser(userMapper.toDTO(event.getUser()));
        }
        return eventDTO;
    }

    public EventSearchPublicDTO toSearchPublicDTO(Event event) {
        EventSearchPublicDTO eventDTO = modelMapper.map(event, EventSearchPublicDTO.class);
        eventDTO.setPoster(fileMapper.toDTO(event.getPoster()));
        eventDTO.setProvince(provinceMapper.toDTO(event.getProvince()));
        eventDTO.setCategory((event.getCategory() != null && event.getCategory().getDeletedAt() != null)
                ? null
                : categoryMapper.toDTO(event.getCategory()));
        return eventDTO;
    }

    public EventInfoDTO toInfoDTO(Event event) {
        EventInfoDTO eventInfoDTO = modelMapper.map(event, EventInfoDTO.class);
        eventInfoDTO.setBanner(fileMapper.toDTO(event.getBanner()));
        eventInfoDTO.setPoster(fileMapper.toDTO(event.getPoster()));
        eventInfoDTO.setOrganizerLogo(fileMapper.toDTO(event.getOrganizerLogo()));
        eventInfoDTO.setProvince(provinceMapper.toDTO(event.getProvince()));
        eventInfoDTO.setCategory((event.getCategory() != null && event.getCategory().getDeletedAt() != null)
                ? null
                : categoryMapper.toDTO(event.getCategory()));
        List<ShowInfoDTO> showInfoDTOS = event.getShows().stream()
                .filter(show -> show.getDeletedAt() == null
                        && show.getStatus() != ShowStatus.DRAFT
                        && show.getStatus() != ShowStatus.DELETED)
                .map(showMapper::toInfoDTO)
                .collect(Collectors.toList());
        eventInfoDTO.setShows(showInfoDTOS);
        return eventInfoDTO;
    }

    public EventSyncDTO toSyncDTO(Event event, String action) {
        String normalizedAction = action != null ? action.trim() : "UPSERT";
        EventSyncDTO.EventSyncDTOBuilder builder = EventSyncDTO.builder()
                .eventId(event.getId())
                .action(normalizedAction)
                .version(event.getVersion())
                .status(event.getStatus())
                .deleted(event.getDeletedAt() != null);

        if (!"DELETE".equalsIgnoreCase(normalizedAction)) {
            builder.name(event.getName())
                    .descriptionText(event.getDescriptionText())
                    .location(event.getLocation())
                    .address(event.getAddress())
                    .organizerName(event.getOrganizerName())
                    .minPrice(event.getMinPrice())
                    .startTime(event.getStartTime())
                    .endTime(event.getEndTime());

            if (event.getProvince() != null) {
                builder.provinceId(event.getProvince().getId())
                        .provinceName(event.getProvince().getName());
            }
            if (event.getCategory() != null) {
                builder.categoryId(event.getCategory().getId())
                        .categoryName(event.getCategory().getName());
            }
            if (event.getPoster() != null) {
                builder.posterId(event.getPoster().getId())
                        .posterUrl(event.getPoster().getUrl());
            }
        }

        return builder.build();
    }
}
