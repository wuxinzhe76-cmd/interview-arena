package com.charles.interview.arena.memory.mq;

/**
 * 记忆抽取事件（Kafka 消息体，JSON 序列化）
 * <p>
 * attemptId 对应 review_attempt_log.attempt_id，消费端据此幂等防重。
 * 仅在用户有作答原文时发送（浏览/已背诵无原文不抽取）。
 * occurredAt 用 ISO-8601 字符串，避免 Kafka JsonSerializer 默认
 * ObjectMapper 缺少 JavaTimeModule 导致 LocalDateTime 序列化失败。
 */
public record MemoryExtractEvent(
        String attemptId,
        Long userId,
        Long questionId,
        String questionTitle,
        String standardPoints,
        String userAnswer,
        String occurredAt) {
}
