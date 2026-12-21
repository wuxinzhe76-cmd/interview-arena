package com.charles.interview.arena.agent.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

import com.charles.interview.arena.agent.memory.retrieval.KnowledgeRetriever;
import com.charles.interview.arena.model.dto.internal.RetrievalItem;
import com.charles.interview.arena.model.dto.internal.RetrievalRequest;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * KnowledgeRetriever 的跨服务实现（面试服务侧）
 * <p>
 * 单体时代由题库域 HybridRetriever 直接实现该接口；微服务化后
 * 知识检索能力归属题库服务，本适配器经 Feign 调用 /api/internal/retrieval/hybrid，
 * 把检索结果还原为 Spring AI Document，保持 MultiStrategyMemoryRetriever 零改动。
 * <p>
 * 题库服务不可用时降级为空列表（记忆检索少一路，不阻断面试主流程）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FeignKnowledgeRetriever implements KnowledgeRetriever {

    private final QuestionServiceClient questionServiceClient;

    private static final int TOP_K = 20;

    @Override
    public List<Document> retrieve(String query) {
        try {
            var resp = questionServiceClient.hybridRetrieve(new RetrievalRequest(query, TOP_K));
            List<RetrievalItem> items = resp != null && resp.getData() != null ? resp.getData() : List.of();
            List<Document> docs = new ArrayList<>();
            for (RetrievalItem item : items) {
                Map<String, Object> meta = new HashMap<>();
                meta.put("questionId", item.questionId());
                meta.put("title", item.title() != null ? item.title() : "");
                if (item.score() != null) {
                    meta.put("score", item.score());
                }
                docs.add(new Document(item.content() != null ? item.content() : "", meta));
            }
            return docs;
        } catch (Exception e) {
            log.warn("跨服务知识检索失败(降级为空): query='{}', err={}", query, e.getMessage());
            return List.of();
        }
    }
}
