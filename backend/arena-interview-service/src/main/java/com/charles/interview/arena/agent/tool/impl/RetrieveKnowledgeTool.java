package com.charles.interview.arena.agent.tool.impl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.charles.interview.arena.agent.client.QuestionServiceClient;
import com.charles.interview.arena.agent.guardrail.tool.ToolPermission;
import com.charles.interview.arena.agent.tool.api.Tool;
import com.charles.interview.arena.agent.tool.api.ToolInput;
import com.charles.interview.arena.agent.tool.api.ToolResult;
import com.charles.interview.arena.model.dto.internal.RetrievalItem;
import com.charles.interview.arena.model.dto.internal.RetrievalRequest;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 题库知识检索工具（RAG 封装为模型可调用工具）
 * <p>
 * 检索链路（向量 + BM25 + RRF 融合 → Cross-Encoder 精排 Top-5）
 * 已下沉到题库服务 /api/internal/retrieval/hybrid，
 * 本工具经 Feign 调用，保持「题目数据访问只发生在题库服务」的边界。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RetrieveKnowledgeTool implements Tool {

    private final QuestionServiceClient questionServiceClient;

    private static final int TOP_K = 5;

    @Override
    public String getName() { return "retrieveKnowledge"; }

    @Override
    public String getDescription() { return "检索面试题库（权威知识源，混合检索+精排，返回最相关的题目与答案内容）"; }

    @Override
    public String getInputSchema() {
        return "{\"query\": \"string, 检索关键词或问题\"}";
    }

    @Override
    public ToolPermission.Level getPermissionLevel() { return ToolPermission.Level.READ; }

    @Override
    public ToolResult execute(ToolInput input) {
        String query = input.getString("query");
        if (query == null || query.isBlank()) {
            return ToolResult.failure("缺少必要参数: query");
        }

        try {
            var resp = questionServiceClient.hybridRetrieve(new RetrievalRequest(query, TOP_K));
            List<RetrievalItem> items = resp != null && resp.getData() != null
                    ? resp.getData() : List.of();

            List<Map<String, Object>> docs = new ArrayList<>();
            for (RetrievalItem item : items) {
                Map<String, Object> doc = new HashMap<>();
                doc.put("questionId", item.questionId());
                doc.put("title", item.title() != null ? item.title() : "");
                doc.put("content", item.content());
                docs.add(doc);
            }

            log.info("题库检索: query='{}', 命中 {} 条", query, docs.size());
            return ToolResult.success(docs);
        } catch (Exception e) {
            log.warn("题库检索失败: query='{}', err={}", query, e.getMessage());
            return ToolResult.failure("题库检索失败: " + e.getMessage());
        }
    }
}
