package com.example.event.service.Impl;

import com.example.event.config.QdrantConfig;
import com.example.event.config.security.SecurityUtils;
import com.example.event.constant.EventStatus;
import com.example.event.dto.CategoryDTO;
import com.example.event.dto.EventSearchPublicDTO;
import com.example.event.dto.EventSyncDTO;
import com.example.event.dto.FileDTO;
import com.example.event.dto.ProvinceDTO;
import com.example.event.dto.SparseVectorDTO;
import com.example.event.dto.request.EventSearchPublicReq;
import com.example.event.dto.response.KeysetPageResponse;
import com.example.event.repository.FavoriteRepository;
import com.example.event.service.GeminiEmbeddingService;
import com.example.event.service.QdrantClientService;
import com.example.event.service.VietnameseBm25TokenizerService;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.f4b6a3.ulid.Ulid;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

@Service
@Slf4j
@RequiredArgsConstructor
public class QdrantClientServiceImpl implements QdrantClientService {

    private final RestClient qdrantRestClient;
    private final QdrantConfig qdrantConfig;
    private final GeminiEmbeddingService geminiEmbeddingService;
    private final VietnameseBm25TokenizerService bm25TokenizerService;
    private final FavoriteRepository favoriteRepository;
    private final SecurityUtils securityUtils;

    @Value("${app.recommendation.score-threshold:0.1}")
    private double recommendationScoreThreshold;

    private static final ZoneOffset VN_OFFSET = ZoneOffset.ofHours(7);

    @PostConstruct
    public void onStart() {
        try {
            initCollectionIfNotExists();
            initUsersCollectionIfNotExists();
        } catch (Exception e) {
            log.warn("[QDRANT] Chưa thể kết nối hoặc khởi tạo collection Qdrant khi startup: {}", e.getMessage());
        }
    }

    @Override
    public void initCollectionIfNotExists() {
        String collection = qdrantConfig.getCollectionName();
        try {
            // 1. Kiểm tra collection đã tồn tại chưa
            boolean exists = false;
            try {
                JsonNode res = qdrantRestClient.get()
                        .uri("/collections/{collection}", collection)
                        .retrieve()
                        .body(JsonNode.class);
                if (res != null && "ok".equals(res.path("status").asText())) {
                    exists = true;
                    log.info("[QDRANT] Collection '{}' đã tồn tại.", collection);
                }
            } catch (Exception ex) {
                // Collection chưa tồn tại (404)
                exists = false;
            }

            if (!exists) {
                log.info("[QDRANT] Đang tạo collection '{}' với cấu hình Hybrid (2-Dense + 1-Sparse BM25)...",
                        collection);
                Map<String, Object> body = Map.of(
                        "vectors", Map.of(
                                "core_dense", Map.of("size", 768, "distance", "Cosine"),
                                "desc_dense", Map.of("size", 768, "distance", "Cosine")),
                        "sparse_vectors", Map.of(
                                "text_bm25", Map.of("modifier", "idf")));

                qdrantRestClient.put()
                        .uri("/collections/{collection}", collection)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity();
                log.info("[QDRANT] Đã tạo thành công collection '{}'.", collection);
            } else {
                ensureSparseVectorConfig(collection);
            }

            // 2. Đảm bảo các payload indexes được tạo
            createPayloadIndexes(collection);

        } catch (Exception e) {
            log.error("[QDRANT] Lỗi khởi tạo collection '{}': {}", collection, e.getMessage(), e);
        }
    }

    private void ensureSparseVectorConfig(String collection) {
        try {
            JsonNode res = qdrantRestClient.get()
                    .uri("/collections/{collection}", collection)
                    .retrieve()
                    .body(JsonNode.class);

            boolean hasSparse = res != null && res.path("result")
                    .path("config")
                    .path("params")
                    .path("sparse_vectors")
                    .has("text_bm25");

            if (!hasSparse) {
                log.info("[QDRANT] Collection '{}' chưa có sparse vector 'text_bm25'. Đang bổ sung...", collection);
                Map<String, Object> body = Map.of("sparse", Map.of("modifier", "idf"));
                qdrantRestClient.put()
                        .uri("/collections/{collection}/vectors/text_bm25", collection)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity();
                log.info("[QDRANT] Đã bổ sung thành công sparse vector 'text_bm25' cho collection '{}'.", collection);
            }
        } catch (Exception e) {
            log.warn("[QDRANT] Không thể tự động bổ sung sparse vector 'text_bm25' cho collection '{}': {}", collection,
                    e.getMessage());
        }
    }

    @Override
    public long countPoints() {
        String collection = qdrantConfig.getCollectionName();
        try {
            JsonNode res = qdrantRestClient.post()
                    .uri("/collections/{collection}/points/count", collection)
                    .body(Collections.emptyMap())
                    .retrieve()
                    .body(JsonNode.class);
            if (res != null && res.has("result") && res.get("result").has("count")) {
                return res.get("result").get("count").asLong(0L);
            }
        } catch (Exception e) {
            log.warn("[QDRANT] Không thể lấy số lượng point của collection '{}': {}", collection, e.getMessage());
        }
        return 0L;
    }

    private void createPayloadIndexes(String collection) {
        String[] keywords = { "status", "provinceId", "categoryId" };
        for (String field : keywords) {
            createSingleIndex(collection, field, "keyword");
        }
        String[] integers = { "minPrice", "startTime", "endTime" };
        for (String field : integers) {
            createSingleIndex(collection, field, "integer");
        }
    }

    private void createSingleIndex(String collection, String fieldName, String schemaType) {
        try {
            Map<String, Object> body = Map.of(
                    "field_name", fieldName,
                    "field_schema", schemaType);
            qdrantRestClient.put()
                    .uri("/collections/{collection}/index", collection)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.debug("[QDRANT] Index '{}' có thể đã tồn tại: {}", fieldName, e.getMessage());
        }
    }

    @Override
    public void upsertEvent(EventSyncDTO eventSyncDTO) {
        if (eventSyncDTO == null || eventSyncDTO.getEventId() == null) {
            return;
        }

        // Chỉ lưu các sự kiện PUBLISHED vào Qdrant
        if (eventSyncDTO.isDeleted() || eventSyncDTO.getStatus() != EventStatus.PUBLISHED) {
            log.info("[QDRANT] Event {} không ở trạng thái PUBLISHED ({}), xóa khỏi Qdrant nếu có.",
                    eventSyncDTO.getEventId(), eventSyncDTO.getStatus());
            deleteEvent(eventSyncDTO.getEventId());
            return;
        }

        try {
            String eventId = eventSyncDTO.getEventId();
            String uuid = Ulid.from(eventId).toUuid().toString();

            // 1. Chuẩn bị text cho 3 vectors
            String categoryName = Objects.requireNonNullElse(eventSyncDTO.getCategoryName(), "");
            String provinceName = Objects.requireNonNullElse(eventSyncDTO.getProvinceName(), "");
            String organizerName = Objects.requireNonNullElse(eventSyncDTO.getOrganizerName(), "");
            String eventLocation = Objects.requireNonNullElse(eventSyncDTO.getLocation(), "");

            // Vector 1: core_dense
            String coreText = String.join(" ",
                    Objects.requireNonNullElse(eventSyncDTO.getName(), ""),
                    categoryName,
                    organizerName,
                    provinceName,
                    eventLocation).trim();

            // Vector 2: desc_dense
            String descText = Objects.requireNonNullElse(eventSyncDTO.getDescriptionText(), "");

            List<Float> coreVector = geminiEmbeddingService.getEmbedding(coreText);
            List<Float> descVector = geminiEmbeddingService.getEmbedding(descText);

            if (coreVector.isEmpty() && descVector.isEmpty()) {
                log.warn("[QDRANT] Không thể sinh vector cho event {}. Bỏ qua upsert.", eventId);
                return;
            }

            // 2. Chuẩn bị payload
            Map<String, Object> payload = new HashMap<>();
            payload.put("id", eventId);
            payload.put("name", eventSyncDTO.getName());
            payload.put("location", eventSyncDTO.getLocation());
            payload.put("address", eventSyncDTO.getAddress());
            payload.put("status", eventSyncDTO.getStatus().name());
            payload.put("minPrice", eventSyncDTO.getMinPrice() != null ? eventSyncDTO.getMinPrice() : 0L);
            payload.put("organizerName", organizerName);
            if (eventSyncDTO.getVersion() != null) {
                payload.put("version", eventSyncDTO.getVersion());
            }

            if (eventSyncDTO.getStartTime() != null) {
                payload.put("startTime", eventSyncDTO.getStartTime().toEpochSecond(VN_OFFSET));
            }
            if (eventSyncDTO.getEndTime() != null) {
                payload.put("endTime", eventSyncDTO.getEndTime().toEpochSecond(VN_OFFSET));
            }
            if (eventSyncDTO.getProvinceId() != null || eventSyncDTO.getProvinceName() != null) {
                payload.put("provinceId", eventSyncDTO.getProvinceId());
                payload.put("provinceName", eventSyncDTO.getProvinceName());
            }
            if (eventSyncDTO.getCategoryId() != null || eventSyncDTO.getCategoryName() != null) {
                payload.put("categoryId", eventSyncDTO.getCategoryId());
                payload.put("categoryName", eventSyncDTO.getCategoryName());
            }
            if (eventSyncDTO.getPosterId() != null || eventSyncDTO.getPosterUrl() != null) {
                payload.put("posterId", eventSyncDTO.getPosterId());
                payload.put("posterUrl", eventSyncDTO.getPosterUrl());
            }

            // Vector 3: text_bm25 (Sparse Vector có Field Boosting giữa Core và
            // Description)
            SparseVectorDTO sparseVector = bm25TokenizerService.toDocumentSparseVector(coreText, descText, 100);

            // 3. Chuẩn bị vector data (Hybrid: 2-Dense Vector Gemini AI + 1-Sparse Vector
            // BM25)
            // Chỉ lưu những vector thực sự có dữ liệu, không mượn chéo để tránh méo mó điểm
            // xếp hạng
            Map<String, Object> vectors = new HashMap<>();
            if (!coreVector.isEmpty()) {
                vectors.put("core_dense", coreVector);
            }
            if (!descVector.isEmpty()) {
                vectors.put("desc_dense", descVector);
            }
            if (sparseVector != null && !sparseVector.isEmpty()) {
                vectors.put("text_bm25", Map.of(
                        "indices", sparseVector.getIndices(),
                        "values", sparseVector.getValues()));
            }

            Map<String, Object> point = Map.of(
                    "id", uuid,
                    "vector", vectors,
                    "payload", payload);

            Map<String, Object> requestBody = Map.of("points", List.of(point));

            String collection = qdrantConfig.getCollectionName();
            qdrantRestClient.put()
                    .uri("/collections/{collection}/points?wait=true", collection)
                    .body(requestBody)
                    .retrieve()
                    .toBodilessEntity();

            log.info("[QDRANT] Đã upsert point thành công cho eventId={} (uuid={})", eventId, uuid);

        } catch (Exception e) {
            log.error("[QDRANT] Lỗi upsert event {}: {}", eventSyncDTO.getEventId(), e.getMessage(), e);
            throw new RuntimeException("Lỗi đồng bộ Qdrant", e);
        }
    }

    @Override
    public void deleteEvent(String eventId) {
        if (eventId == null || eventId.isBlank()) {
            return;
        }

        try {
            String uuid = Ulid.from(eventId).toUuid().toString();
            String collection = qdrantConfig.getCollectionName();

            Map<String, Object> requestBody = Map.of("points", List.of(uuid));

            qdrantRestClient.post()
                    .uri("/collections/{collection}/points/delete?wait=true", collection)
                    .body(requestBody)
                    .retrieve()
                    .toBodilessEntity();

            log.info("[QDRANT] Đã xóa point thành công cho eventId={} (uuid={})", eventId, uuid);

        } catch (Exception e) {
            log.error("[QDRANT] Lỗi xóa event {}: {}", eventId, e.getMessage(), e);
            throw new RuntimeException("Lỗi xóa point Qdrant", e);
        }
    }

    @Override
    public KeysetPageResponse<EventSearchPublicDTO, String> searchHybrid(EventSearchPublicReq req) {
        int pageSize = (req.getSize() != null && req.getSize() > 0) ? req.getSize() : 8;
        int fetchLimit = pageSize + 1; // Lấy dư 1 để xác định hasNext

        // Parse offset từ nextId (nếu có, dạng số offset integer: "0", "8", "16"...)
        int offset = 0;
        if (req.getNextId() != null && !req.getNextId().isBlank()) {
            try {
                offset = Integer.parseInt(req.getNextId().trim());
            } catch (NumberFormatException ignored) {
                offset = 0;
            }
        }

        // 1. Xây dựng bộ lọc payload (Must match Filter)
        List<Map<String, Object>> mustFilters = new ArrayList<>();
        mustFilters.add(Map.of("key", "status", "match", Map.of("value", EventStatus.PUBLISHED.name())));

        if (req.getProvinceId() != null && !req.getProvinceId().isBlank()) {
            mustFilters.add(Map.of("key", "provinceId", "match", Map.of("value", req.getProvinceId().trim())));
        }

        if (req.getCategoryIds() != null && !req.getCategoryIds().isEmpty()) {
            mustFilters.add(Map.of("key", "categoryId", "match", Map.of("any", req.getCategoryIds())));
        }

        if (req.getMinPrice() != null && req.getMinPrice() > 0) {
            mustFilters.add(Map.of("key", "minPrice", "range", Map.of("gte", req.getMinPrice())));
        }

        // Time Overlap: startTime <= req.endTime AND endTime >= req.startTime
        if (req.getStartTime() != null && req.getEndTime() != null) {
            long reqStartSec = req.getStartTime().toEpochSecond(VN_OFFSET);
            long reqEndSec = req.getEndTime().toEpochSecond(VN_OFFSET);
            mustFilters.add(Map.of("key", "startTime", "range", Map.of("lte", reqEndSec)));
            mustFilters.add(Map.of("key", "endTime", "range", Map.of("gte", reqStartSec)));
        } else if (req.getStartTime() != null) {
            long reqStartSec = req.getStartTime().toEpochSecond(VN_OFFSET);
            mustFilters.add(Map.of("key", "endTime", "range", Map.of("gte", reqStartSec)));
        } else if (req.getEndTime() != null) {
            long reqEndSec = req.getEndTime().toEpochSecond(VN_OFFSET);
            mustFilters.add(Map.of("key", "startTime", "range", Map.of("lte", reqEndSec)));
        }

        Map<String, Object> filter = Map.of("must", mustFilters);
        String collection = qdrantConfig.getCollectionName();

        List<JsonNode> pointNodes = new ArrayList<>();

        try {
            boolean hasKeyword = req.getKeyword() != null && !req.getKeyword().trim().isEmpty();

            if (hasKeyword) {
                // === HYBRID SEARCH: DBSF CHUẨN HÓA TỪNG NHÁNH + FORMULA QUERY NHÂN TRỌNG SỐ
                // ===
                String keyword = req.getKeyword().trim();
                List<Float> queryDense = geminiEmbeddingService.getEmbedding(keyword);
                SparseVectorDTO querySparse = bm25TokenizerService.toQuerySparseVector(keyword);

                List<Map<String, Object>> prefetchList = new ArrayList<>();
                List<Map<String, Object>> formulaSum = new ArrayList<>();

                // Prefetch limit động theo offset + fetchLimit để đảm bảo phân trang sâu không
                // bị hụt kết quả
                int prefetchLimit = Math.max(100, offset + fetchLimit + 20);

                if (!queryDense.isEmpty()) {
                    // Nhánh 0: core_dense (chuẩn hóa DBSF)
                    int coreIdx = prefetchList.size();
                    prefetchList.add(Map.of(
                            "prefetch", List.of(Map.of(
                                    "query", queryDense,
                                    "using", "core_dense",
                                    "limit", prefetchLimit)),
                            "query", Map.of("fusion", "dbsf"),
                            "limit", prefetchLimit));
                    formulaSum
                            .add(Map.of("mult", List.of(qdrantConfig.getWeightCoreDense(), "$score[" + coreIdx + "]")));

                    // Nhánh 1: desc_dense (chuẩn hóa DBSF)
                    int descIdx = prefetchList.size();
                    prefetchList.add(Map.of(
                            "prefetch", List.of(Map.of(
                                    "query", queryDense,
                                    "using", "desc_dense",
                                    "limit", prefetchLimit)),
                            "query", Map.of("fusion", "dbsf"),
                            "limit", prefetchLimit));
                    formulaSum
                            .add(Map.of("mult", List.of(qdrantConfig.getWeightDescDense(), "$score[" + descIdx + "]")));
                }

                if (querySparse != null && !querySparse.isEmpty()) {
                    // Nhánh 2: text_bm25 (chuẩn hóa DBSF)
                    int bm25Idx = prefetchList.size();
                    prefetchList.add(Map.of(
                            "prefetch", List.of(Map.of(
                                    "query", Map.of(
                                            "indices", querySparse.getIndices(),
                                            "values", querySparse.getValues()),
                                    "using", "text_bm25",
                                    "limit", prefetchLimit)),
                            "query", Map.of("fusion", "dbsf"),
                            "limit", prefetchLimit));
                    formulaSum
                            .add(Map.of("mult", List.of(qdrantConfig.getWeightTextBm25(), "$score[" + bm25Idx + "]")));
                }

                Map<String, Object> queryBody = new HashMap<>();
                if (!prefetchList.isEmpty()) {
                    queryBody.put("prefetch", prefetchList);
                    queryBody.put("query", Map.of("formula", Map.of("sum", formulaSum)));
                    if (qdrantConfig.getHybridScoreThreshold() > 0) {
                        queryBody.put("score_threshold", qdrantConfig.getHybridScoreThreshold());
                    }
                }

                queryBody.put("filter", filter);
                queryBody.put("limit", fetchLimit);
                queryBody.put("offset", offset);
                queryBody.put("with_payload", true);

                JsonNode response = qdrantRestClient.post()
                        .uri("/collections/{collection}/points/query", collection)
                        .body(queryBody)
                        .retrieve()
                        .body(JsonNode.class);

                if (response != null && response.has("result") && response.get("result").has("points")) {
                    response.get("result").get("points").forEach(point -> {
                        log.info("[QDRANT-SCORE] Điểm Qdrant: {} | Sự kiện: {} | Địa điểm: {}",
                                point.path("score").asDouble(),
                                point.path("payload").path("name").asText(),
                                point.path("payload").path("location").asText());
                        pointNodes.add(point);
                    });
                }

            } else {
                // === KHÔNG CÓ TỪ KHÓA -> QUERY / FILTER THƯỜNG VỚI INTEGER OFFSET ===
                Map<String, Object> queryNoKeyword = new HashMap<>();
                queryNoKeyword.put("filter", filter);
                queryNoKeyword.put("limit", fetchLimit);
                queryNoKeyword.put("offset", offset);
                queryNoKeyword.put("with_payload", true);

                JsonNode response = qdrantRestClient.post()
                        .uri("/collections/{collection}/points/query", collection)
                        .body(queryNoKeyword)
                        .retrieve()
                        .body(JsonNode.class);

                if (response != null && response.has("result") && response.get("result").has("points")) {
                    response.get("result").get("points").forEach(point -> {
                        log.info("[QDRANT-SCORE] Điểm Qdrant: {} | Sự kiện: {} | Địa điểm: {}",
                                point.path("score").asDouble(),
                                point.path("payload").path("name").asText(),
                                point.path("payload").path("location").asText());
                        pointNodes.add(point);
                    });
                }
            }

        } catch (Exception e) {
            log.error("[QDRANT] Lỗi tìm kiếm Hybrid Search: {}", e.getMessage(), e);
            throw new RuntimeException("Lỗi tìm kiếm Hybrid", e);
        }

        // 2. Chuyển đổi payload thành EventSearchPublicDTO
        boolean hasNext = pointNodes.size() > pageSize;
        int sliceLimit = Math.min(pointNodes.size(), pageSize);

        List<EventSearchPublicDTO> dtos = new ArrayList<>(sliceLimit);
        for (int i = 0; i < sliceLimit; i++) {
            JsonNode payloadNode = pointNodes.get(i).get("payload");
            if (payloadNode != null) {
                dtos.add(mapPayloadToDTO(payloadNode));
            }
        }

        // 3. Map isSaved nếu người dùng đã đăng nhập
        String currentUserId = securityUtils.getCurrentUserId();
        if (currentUserId != null && !dtos.isEmpty()) {
            List<String> eventIds = dtos.stream().map(EventSearchPublicDTO::getId).toList();
            Set<String> savedEventIds = favoriteRepository.findSavedEventIds(currentUserId, eventIds);
            dtos.forEach(dto -> dto.setIsSaved(savedEventIds.contains(dto.getId())));
        } else {
            dtos.forEach(dto -> dto.setIsSaved(false));
        }

        String nextIdStr = hasNext ? String.valueOf(offset + pageSize) : null;

        return KeysetPageResponse.<EventSearchPublicDTO, String>builder()
                .content(dtos)
                .hasNext(hasNext)
                .nextId(nextIdStr)
                .build();
    }

    private EventSearchPublicDTO mapPayloadToDTO(JsonNode payload) {
        EventSearchPublicDTO.EventSearchPublicDTOBuilder builder = EventSearchPublicDTO.builder()
                .id(payload.path("id").asText(null))
                .name(payload.path("name").asText(null))
                .location(payload.path("location").asText(null))
                .address(payload.path("address").asText(null))
                .minPrice(payload.path("minPrice").asLong(0L));

        String statusStr = payload.path("status").asText(null);
        if (statusStr != null) {
            try {
                builder.status(EventStatus.valueOf(statusStr));
            } catch (Exception ignored) {
            }
        }

        if (payload.hasNonNull("startTime")) {
            long startSec = payload.get("startTime").asLong();
            builder.startTime(LocalDateTime.ofEpochSecond(startSec, 0, VN_OFFSET));
        }

        if (payload.hasNonNull("endTime")) {
            long endSec = payload.get("endTime").asLong();
            builder.endTime(LocalDateTime.ofEpochSecond(endSec, 0, VN_OFFSET));
        }

        if (payload.hasNonNull("provinceId")) {
            builder.province(ProvinceDTO.builder()
                    .id(payload.path("provinceId").asText())
                    .name(payload.path("provinceName").asText(null))
                    .build());
        }

        if (payload.hasNonNull("categoryId")) {
            builder.category(CategoryDTO.builder()
                    .id(payload.path("categoryId").asText())
                    .name(payload.path("categoryName").asText(null))
                    .build());
        }

        if (payload.hasNonNull("posterId") || payload.hasNonNull("posterUrl")) {
            builder.poster(FileDTO.builder()
                    .id(payload.path("posterId").asText(null))
                    .url(payload.path("posterUrl").asText(null))
                    .build());
        }

        return builder.build();
    }

    @Override
    public void initUsersCollectionIfNotExists() {
        String collection = qdrantConfig.getUsersCollectionName();
        try {
            boolean exists = false;
            try {
                JsonNode res = qdrantRestClient.get()
                        .uri("/collections/{collection}", collection)
                        .retrieve()
                        .body(JsonNode.class);
                if (res != null && "ok".equalsIgnoreCase(res.path("status").asText())) {
                    exists = true;
                    log.info("[QDRANT-USERS] Collection '{}' đã tồn tại.", collection);
                }
            } catch (Exception ex) {
                exists = false;
            }

            if (!exists) {
                log.info("[QDRANT-USERS] Đang tạo collection '{}' với cấu hình Sparse Vector cho người dùng...",
                        collection);
                Map<String, Object> body = Map.of(
                        "sparse_vectors", Map.of(
                                "user_sparse", Map.of()));

                qdrantRestClient.put()
                        .uri("/collections/{collection}", collection)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity();
                log.info("[QDRANT-USERS] Đã tạo thành công collection '{}'.", collection);
            }
        } catch (Exception e) {
            log.error("[QDRANT-USERS] Lỗi khi kiểm tra/tạo collection '{}': {}", collection, e.getMessage(), e);
        }
    }

    @Override
    public void upsertUserSparseVectors(List<Map<String, Object>> userPoints) {
        if (userPoints == null || userPoints.isEmpty()) {
            return;
        }
        initUsersCollectionIfNotExists();
        String collection = qdrantConfig.getUsersCollectionName();
        try {
            Map<String, Object> body = Map.of("points", userPoints);
            qdrantRestClient.put()
                    .uri("/collections/{collection}/points", collection)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
            log.debug("[QDRANT-USERS] Đã upsert {} điểm sparse vector người dùng vào '{}'.", userPoints.size(),
                    collection);
        } catch (Exception e) {
            log.error("[QDRANT-USERS] Lỗi khi upsert sparse vectors vào '{}': {}", collection, e.getMessage(), e);
        }
    }

    @Override
    public List<String> findSimilarUserIds(String userId, int limit) {
        initUsersCollectionIfNotExists();
        String collection = qdrantConfig.getUsersCollectionName();
        try {
            String userPointId;
            try {
                userPointId = Ulid.from(userId).toUuid().toString();
            } catch (Exception e) {
                userPointId = userId;
            }

            // Truy vấn láng giềng gần nhất theo Sparse Vector (chuẩn hóa Cosine Similarity
            // trong khoảng 0.0 -> 1.0)
            // recommendationScoreThreshold mặc định = 0.1: Chỉ giữ lại người dùng có độ
            // tương đồng dương đáng kể
            int queryLimit = limit > 0 ? limit : 10;
            Map<String, Object> userQueryBody = new HashMap<>();
            userQueryBody.put("query", Map.of("nearest", userPointId));
            userQueryBody.put("using", "user_sparse");
            userQueryBody.put("limit", queryLimit);
            userQueryBody.put("score_threshold", recommendationScoreThreshold);
            userQueryBody.put("with_payload", true);

            JsonNode response = qdrantRestClient.post()
                    .uri("/collections/{collection}/points/query", collection)
                    .body(userQueryBody)
                    .retrieve()
                    .body(JsonNode.class);

            List<String> similarUserIds = new ArrayList<>();
            JsonNode pointsNode = response.path("result").path("points");
            if (pointsNode.isArray()) {
                for (JsonNode pointNode : pointsNode) {
                    String pointUserId = pointNode.path("payload").path("userId").asText();
                    if (pointUserId == null || pointUserId.isBlank()) {
                        String pointUuid = pointNode.path("id").asText();
                        try {
                            pointUserId = Ulid.from(UUID.fromString(pointUuid)).toString();
                        } catch (Exception ignored) {
                            pointUserId = pointUuid;
                        }
                    }
                    if (pointUserId != null && !pointUserId.isBlank() && !pointUserId.equals(userId)) {
                        similarUserIds.add(pointUserId);
                    }
                }
            }
            log.debug("[QDRANT-USERS] Tìm thấy {} users tương đồng cho User {}: {}", similarUserIds.size(), userId,
                    similarUserIds);
            return similarUserIds;
        } catch (Exception e) {
            log.warn("[QDRANT-USERS] Không thể tìm users tương đồng cho User {}: {}", userId, e.getMessage());
            return Collections.emptyList();
        }
    }
}
