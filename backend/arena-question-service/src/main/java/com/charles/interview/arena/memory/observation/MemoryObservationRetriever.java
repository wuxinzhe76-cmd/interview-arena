package com.charles.interview.arena.memory.observation;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 记忆观察读时多路召回（BM25 + 时间衰减 + kNN 语义）
 * <p>
 * 关键修正：ES 的 knn 与 collapse 不能同用，分组防挤占改在 Java 侧做——
 * 按 topic_entity 分组，每组只保留最近 N 条（默认 2），既保留时间线演进，
 * 又避免旧记录霸占 Top-K 坑位。最终按时间升序输出，交给大模型做时间线推理。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemoryObservationRetriever {

    private final ElasticsearchClient esClient;
    private final EmbeddingModel embeddingModel;
    private final ObjectMapper objectMapper;

    private static final String SOURCE_FIELDS = """
            ["attempt_id","topic_entity","fact_type","fact_text","created_at"]""";

    /**
     * @param userId       用户隔离（filter 硬条件）
     * @param queryText    当前复习题目/问题文本
     * @param maxPerEntity 每个 topic_entity 最多保留的最近记录数
     * @param totalLimit   最终输出条数上限
     */
    public List<TimelineObservation> recall(Long userId, String queryText, int maxPerEntity, int totalLimit) {
        Map<String, TimelineObservation> merged = new LinkedHashMap<>();
        try {
            // 路1：BM25 关键词 + 指数时间衰减（14d 半衰，2d 宽限）
            String bm25Dsl = """
                    { "size": 30,
                      "query": { "function_score": {
                        "query": { "bool": {
                          "filter": [ { "term": { "user_id": %d } } ],
                          "should": [ { "match": { "fact_text": { "query": %s, "boost": 1.5 } } } ]
                        } },
                        "functions": [ {
                          "exp": { "created_at": { "origin": "now", "scale": "14d", "offset": "2d", "decay": 0.5 } },
                          "weight": 2.0
                        } ],
                        "boost_mode": "sum"
                      } },
                      "_source": %s }
                    """.formatted(userId, objectMapper.writeValueAsString(queryText), SOURCE_FIELDS);
            collect(esClient.search(SearchRequest.of(b -> b
                    .index(MemoryObservationIndexInitializer.INDEX).withJson(new java.io.StringReader(bm25Dsl))),
                    Map.class), merged);

            // 路2：kNN 语义召回（同索引向量路）
            float[] queryVector = embeddingModel.embed(queryText);
            String knnDsl = """
                    { "size": 30,
                      "knn": { "field": "fact_vector", "query_vector": %s, "k": 30, "num_candidates": 100,
                               "filter": { "term": { "user_id": %d } } },
                      "_source": %s }
                    """.formatted(objectMapper.writeValueAsString(queryVector), userId, SOURCE_FIELDS);
            collect(esClient.search(SearchRequest.of(b -> b
                    .index(MemoryObservationIndexInitializer.INDEX).withJson(new java.io.StringReader(knnDsl))),
                    Map.class), merged);
        } catch (Exception e) {
            // 记忆召回失败不阻断复习主流程（无历史记忆也能复习）
            log.warn("记忆观察召回失败（降级为无历史）: userId={}, err={}", userId, e.getMessage());
            return List.of();
        }

        // Java 侧分组防挤占：每个 topic_entity 只留最近 maxPerEntity 条
        Map<String, List<TimelineObservation>> byEntity = new LinkedHashMap<>();
        for (TimelineObservation obs : merged.values()) {
            byEntity.computeIfAbsent(obs.topicEntity(), k -> new ArrayList<>()).add(obs);
        }
        List<TimelineObservation> result = new ArrayList<>();
        for (List<TimelineObservation> group : byEntity.values()) {
            group.sort(Comparator.comparing(TimelineObservation::createdAt).reversed());
            result.addAll(group.subList(0, Math.min(maxPerEntity, group.size())));
        }
        // 时间升序输出（大模型按时间线判断"旧盲区是否已攻克"）
        result.sort(Comparator.comparing(TimelineObservation::createdAt));
        return result.size() > totalLimit ? result.subList(result.size() - totalLimit, result.size()) : result;
    }

    private void collect(SearchResponse<Map> response, Map<String, TimelineObservation> merged) {
        for (var hit : response.hits().hits()) {
            if (hit.source() == null) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> src = objectMapper.convertValue(hit.source(),
                    new TypeReference<Map<String, Object>>() {});
            String attemptId = String.valueOf(src.get("attempt_id"));
            LocalDateTime createdAt = parseTime(String.valueOf(src.get("created_at")));
            if (createdAt == null) {
                continue;
            }
            merged.putIfAbsent(hit.id(), new TimelineObservation(attemptId,
                    String.valueOf(src.get("topic_entity")),
                    String.valueOf(src.get("fact_type")),
                    String.valueOf(src.get("fact_text")), createdAt));
        }
    }

    private LocalDateTime parseTime(String value) {
        try {
            return LocalDateTime.parse(value);
        } catch (Exception e) {
            return null;
        }
    }
}
