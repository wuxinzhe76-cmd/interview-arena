package com.charles.interview.arena.agent.rag.service;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Base64;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 语义缓存（Semantic Cache）
 * <p>
 * 使用游标 {@code SCAN} 替代阻塞式 {@code KEYS}，避免 Redis 单线程卡顿，
 * 并限制单次最大扫描条目（{@value #MAX_SCAN_KEYS}）。
 * 异常自动降级为缓存未命中，不阻塞 RAG 主链路。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SemanticCache {

    private final EmbeddingModel embeddingModel;
    private final StringRedisTemplate redisTemplate;

    private static final String CACHE_PREFIX = "rag:sem_cache:";
    private static final double SIMILARITY_THRESHOLD = 0.95;
    private static final Duration CACHE_TTL = Duration.ofHours(1);
    private static final int MAX_SCAN_KEYS = 500;

    public String get(String query) {
        try {
            float[] queryEmbedding = embeddingModel.embed(query);
            return getByEmbedding(query, queryEmbedding);
        } catch (Exception e) {
            log.warn("语义缓存查询降级跳过: query='{}', err={}", query, e.getMessage());
            return null;
        }
    }

    /**
     * 基于已有向量查询语义缓存（调用方可复用 embedding 避免重复请求模型）
     */
    public String getByEmbedding(String query, float[] queryEmbedding) {
        if (queryEmbedding == null || queryEmbedding.length == 0) {
            return null;
        }
        ScanOptions options = ScanOptions.scanOptions()
                .match(CACHE_PREFIX + "*")
                .count(100)
                .build();
        int scanned = 0;
        try (Cursor<String> cursor = redisTemplate.scan(options)) {
            while (cursor.hasNext() && scanned < MAX_SCAN_KEYS) {
                scanned++;
                String key = cursor.next();
                if (key == null || key.length() <= CACHE_PREFIX.length()) {
                    continue;
                }
                float[] cachedEmbedding = decodeBase64ToFloatArray(key.substring(CACHE_PREFIX.length()));
                double similarity = cosineSimilarity(queryEmbedding, cachedEmbedding);
                if (similarity >= SIMILARITY_THRESHOLD) {
                    String storedAnswer = redisTemplate.opsForValue().get(key);
                    if (storedAnswer != null) {
                        log.info("语义缓存命中：query='{}', similarity={}, scanned={}", query, similarity, scanned);
                        return storedAnswer;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("语义缓存 SCAN 异常降级: err={}", e.getMessage());
        }
        return null;
    }

    public void put(String query, String answer) {
        try {
            float[] embedding = embeddingModel.embed(query);
            putWithEmbedding(query, embedding, answer);
        } catch (Exception e) {
            log.warn("语义缓存写入失败（忽略）: query='{}', err={}", query, e.getMessage());
        }
    }

    public void putWithEmbedding(String query, float[] embedding, String answer) {
        if (embedding == null || embedding.length == 0 || answer == null || answer.isBlank()) {
            return;
        }
        String key = CACHE_PREFIX + encodeFloatArrayToBase64(embedding);
        redisTemplate.opsForValue().set(key, answer, CACHE_TTL);
        log.info("语义缓存写入：query='{}'", query);
    }

    private double cosineSimilarity(float[] a, float[] b) {
        if (a.length != b.length) return 0;
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom == 0 ? 0 : dot / denom;
    }

    private String encodeFloatArrayToBase64(float[] arr) {
        ByteBuffer buffer = ByteBuffer.allocate(arr.length * 4);
        for (float f : arr) buffer.putFloat(f);
        return Base64.getEncoder().encodeToString(buffer.array());
    }

    private float[] decodeBase64ToFloatArray(String base64) {
        byte[] bytes = Base64.getDecoder().decode(base64);
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        float[] arr = new float[bytes.length / 4];
        for (int i = 0; i < arr.length; i++) arr[i] = buffer.getFloat();
        return arr;
    }
}
