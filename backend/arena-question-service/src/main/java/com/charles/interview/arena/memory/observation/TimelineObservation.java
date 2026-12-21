package com.charles.interview.arena.memory.observation;

import java.time.LocalDateTime;

/**
 * 一条带时间戳的原子记忆观察（ES ADD-only 文档的读时形态）
 *
 * @param topicEntity 归一化实体 "大类::细粒度考点"，如 Redis::AOF重写
 * @param factType    BLIND_SPOT / MASTERED / PARTIAL
 */
public record TimelineObservation(
        String attemptId,
        String topicEntity,
        String factType,
        String factText,
        LocalDateTime createdAt) {
}
