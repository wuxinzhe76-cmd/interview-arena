package com.charles.interview.arena.memory.mq;

import java.util.ArrayList;
import java.util.List;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.charles.interview.arena.mapper.QuestionMapper;
import com.charles.interview.arena.memory.service.MemoryCardService;
import com.charles.interview.arena.model.entity.Question;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 学习闭环消费者：DeepTutor 章节学完 → 自动生成 FSRS 复习卡
 * <p>
 * 监听 arena.tutor.knowledge.learned（Python arena-deeptutor-service 生产）。
 * 事件信封：{eventId, eventType, userId, topic, knowledgePoint, relatedTags, ...}。
 * 题目关联优先级：显式 question_ids → 按 topic/knowledgePoint/relatedTags 标题匹配（最多 3 题）。
 * 建卡口径同"已背诵"：首次验证复习强制排在 1 天内，实现「学习 → 复习 → 面试」闭环。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TutorLearnedConsumer {

    private final MemoryCardService memoryCardService;
    private final QuestionMapper questionMapper;
    private final ObjectMapper objectMapper;

    @KafkaListener(topics = "arena.tutor.knowledge.learned", groupId = "arena-tutor-learned")
    public void consume(String message) {
        try {
            JsonNode node = objectMapper.readTree(message);
            long userId = node.hasNonNull("user_id")
                    ? node.path("user_id").asLong() : node.path("userId").asLong();
            if (userId <= 0) {
                log.warn("学习完成事件缺少 userId: {}", message);
                return;
            }

            // 1. 收集关联题目：显式 question_ids 优先
            List<Long> questionIds = new ArrayList<>();
            JsonNode qids = node.path("question_ids");
            if (qids.isArray()) {
                qids.forEach(q -> questionIds.add(q.asLong()));
            }

            // 2. 兜底：按 topic / knowledgePoint / relatedTags 标题匹配
            if (questionIds.isEmpty()) {
                List<String> keywords = new ArrayList<>();
                if (node.hasNonNull("topic")) keywords.add(node.path("topic").asText());
                if (node.hasNonNull("knowledgePoint")) keywords.add(node.path("knowledgePoint").asText());
                JsonNode tags = node.path("relatedTags");
                if (tags.isArray()) tags.forEach(t -> keywords.add(t.asText()));
                for (String kw : keywords) {
                    if (kw == null || kw.isBlank()) continue;
                    List<Question> matched = questionMapper.selectList(
                            new LambdaQueryWrapper<Question>()
                                    .like(Question::getTitle, kw)
                                    .last("LIMIT 3"));
                    for (Question q : matched) {
                        if (!questionIds.contains(q.getId())) questionIds.add(q.getId());
                    }
                    if (!questionIds.isEmpty()) break;
                }
            }

            if (questionIds.isEmpty()) {
                log.info("学习完成事件未关联到题目(跳过建卡): userId={}, topic={}",
                        userId, node.path("topic").asText());
                return;
            }

            int created = 0;
            for (Long qid : questionIds) {
                try {
                    memoryCardService.markMemorized(userId, qid);
                    created++;
                } catch (Exception e) {
                    log.warn("建卡失败(跳过): userId={}, questionId={}, err={}", userId, qid, e.getMessage());
                }
            }
            log.info("学习完成事件处理: userId={}, topic={}, 建卡 {} 张",
                    userId, node.path("topic").asText(), created);
        } catch (Exception e) {
            log.error("学习完成事件消费失败: message={}", message, e);
        }
    }
}
