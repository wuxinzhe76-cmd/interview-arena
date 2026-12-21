package com.charles.interview.arena.memory.mq;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.charles.interview.arena.mapper.ReviewAttemptLogMapper;
import com.charles.interview.arena.memory.observation.MemoryObservationIndexInitializer;
import com.charles.interview.arena.model.entity.ReviewAttemptLog;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import lombok.extern.slf4j.Slf4j;

/**
 * 旁路异步记忆抽取消费者（廉价小模型 + ES 纯 ADD-only）
 * <p>
 * 幂等三重保障：
 * 1. extracted_flag 检查（已抽取直接 ACK）
 * 2. ES 文档 ID 确定性 = attemptId#seq（重投覆盖同一文档而非追加重复）
 * 3. markExtracted 条件 UPDATE（0→1 才算成功）
 * <p>
 * 失败处理：抛异常走 @RetryableTopic 阶梯重试（2s→4s→8s），耗尽进 DLT 人工排查重放。
 */
@Slf4j
@Component
public class MemoryExtractConsumer {

    private final ReviewAttemptLogMapper attemptLogMapper;
    private final ChatClient scoreChatClient;
    private final EmbeddingModel embeddingModel;
    private final ElasticsearchClient esClient;

    public MemoryExtractConsumer(ReviewAttemptLogMapper attemptLogMapper,
                                 @Qualifier("memoryScoreChatClient") ChatClient scoreChatClient,
                                 EmbeddingModel embeddingModel,
                                 ElasticsearchClient esClient) {
        this.attemptLogMapper = attemptLogMapper;
        this.scoreChatClient = scoreChatClient;
        this.embeddingModel = embeddingModel;
        this.esClient = esClient;
    }

    /** 单条原子观察事实（LLM 结构化输出） */
    public record ExtractedFact(String topicEntity, String factType, String factText, String evidenceQuote) {}

    public record ExtractResponse(List<ExtractedFact> facts) {}

    private static final String EXTRACT_PROMPT = """
            你是客观的技术面试记录员。对照【标准考点】与【候选人回答】，抽取最多 3 条原子观察事实。
            规则：
            1. topicEntity 必须归一化为 "大类::细粒度考点"（如 "Redis::AOF重写"）。
            2. factType 只能是 BLIND_SPOT / MASTERED / PARTIAL。
            3. evidenceQuote 必须原样摘录候选人回答片段，严禁脑补未提及的盲区。
            4. factText 用一句中文陈述客观观察，30 字以内。
            【题目】%s
            【标准考点】%s
            【候选人回答】%s
            """;

    @RetryableTopic(
            attempts = "3",
            backoff = @Backoff(delay = 2000, multiplier = 2.0),
            topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE)
    @KafkaListener(topics = MemoryMqConfig.EXTRACT_TOPIC, groupId = "arena-memory-extract")
    public void onMessage(MemoryExtractEvent event) {
        try {
            // 1. 幂等校验（防 MQ 重投重复抽取）
            ReviewAttemptLog logRow = attemptLogMapper.selectOne(new QueryWrapper<ReviewAttemptLog>()
                    .eq("attempt_id", event.attemptId()));
            if (logRow == null || logRow.getExtractedFlag() == 1) {
                return;
            }

            // 2. 廉价小模型单次原子抽取（不查旧库、不做 UPDATE/DELETE）
            String prompt = EXTRACT_PROMPT.formatted(event.questionTitle(),
                    event.standardPoints(), event.userAnswer());
            ExtractResponse response = scoreChatClient.prompt()
                    .user(prompt)
                    .call()
                    .entity(ExtractResponse.class);

            if (response == null || response.facts() == null || response.facts().isEmpty()) {
                attemptLogMapper.markExtracted(event.attemptId());
                return;
            }

            // 3. 批量向量化 + 确定性文档 ID 纯追加写入 ES
            List<String> texts = response.facts().stream().map(ExtractedFact::factText).toList();
            List<float[]> vectors = embeddingModel.embed(texts);

            BulkRequest.Builder bulk = new BulkRequest.Builder();
            for (int i = 0; i < response.facts().size(); i++) {
                ExtractedFact f = response.facts().get(i);
                Map<String, Object> doc = new HashMap<>();
                doc.put("attempt_id", event.attemptId());
                doc.put("user_id", event.userId());
                doc.put("question_id", event.questionId());
                doc.put("topic_entity", f.topicEntity());
                doc.put("fact_type", f.factType());
                doc.put("fact_text", f.factText());
                doc.put("evidence_quote", f.evidenceQuote());
                doc.put("fact_vector", vectors.get(i));
                // 截断到秒：ES date 默认格式解析会拒绝纳秒
                doc.put("created_at", java.time.LocalDateTime.parse(event.occurredAt())
                        .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
                String docId = event.attemptId() + "#" + i;
                bulk.operations(op -> op.index(idx -> idx
                        .index(MemoryObservationIndexInitializer.INDEX)
                        .id(docId)
                        .document(doc)));
            }
            // bulk 不抛项级错误，必须显式检查，否则失败也会被标记"已抽取"
            var bulkResponse = esClient.bulk(bulk.build());
            if (bulkResponse.errors()) {
                String firstError = bulkResponse.items().stream()
                        .filter(it -> it.error() != null)
                        .map(it -> it.error().reason())
                        .findFirst().orElse("unknown");
                throw new IllegalStateException("ES bulk 写入存在失败项: " + firstError);
            }

            // 4. 条件置位（0→1），重投时此处影响行数为 0 但 ES 文档 ID 相同，无重复
            attemptLogMapper.markExtracted(event.attemptId());
            log.info("记忆抽取完成: attemptId={}, facts={}", event.attemptId(), response.facts().size());
        } catch (Exception e) {
            log.error("记忆抽取失败，进入阶梯重试: attemptId={}", event.attemptId(), e);
            // 抛异常触发 @RetryableTopic 重试；重试耗尽进 DLT
            throw new IllegalStateException("记忆抽取失败: attemptId=" + event.attemptId(), e);
        }
    }

    /** 重试耗尽进死信：记录日志，人工排查后可重放 */
    @DltHandler
    public void handleDlt(MemoryExtractEvent event) {
        log.error("记忆抽取重试耗尽进死信: attemptId={}, userId={}", event.attemptId(), event.userId());
    }
}
