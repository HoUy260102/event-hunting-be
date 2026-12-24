package com.example.event.service;

import com.example.event.dto.EventSearchPublicDTO;
import com.example.event.dto.EventSyncDTO;
import com.example.event.dto.request.EventSearchPublicReq;
import com.example.event.dto.response.KeysetPageResponse;

import java.util.List;
import java.util.Map;

public interface QdrantClientService {

    void initCollectionIfNotExists();

    long countPoints();

    void upsertEvent(EventSyncDTO eventSyncDTO);

    void deleteEvent(String eventId);

    KeysetPageResponse<EventSearchPublicDTO, String> searchHybrid(EventSearchPublicReq req);

    void initUsersCollectionIfNotExists();

    void upsertUserSparseVectors(List<Map<String, Object>> userPoints);

    List<String> findSimilarUserIds(String userId, int limit);
}
