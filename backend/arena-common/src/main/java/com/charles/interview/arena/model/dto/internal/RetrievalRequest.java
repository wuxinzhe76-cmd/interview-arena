package com.charles.interview.arena.model.dto.internal;

/**
 * 内部混合检索请求（向量 + BM25 → RRF → Cross-Encoder 精排）
 */
public record RetrievalRequest(String query, Integer topK) {
}
