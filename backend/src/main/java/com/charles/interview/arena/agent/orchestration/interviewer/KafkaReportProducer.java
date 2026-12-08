package com.charles.interview.arena.agent.orchestration.interviewer;

import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;

/**
 * 面试报告 Kafka 生产者(替代 RabbitMQ Producer)
 * <p>
 * 面试结束时发送事件到 Kafka Topic,
 * 消费者异步生成报告 + 记忆整合。
 * <p>
 * 注意：发送为异步执行，避免 Kafka 不可用时阻塞主线程导致 HTTP 504。
 */
@Component
@RequiredArgsConstructor
public class KafkaReportProducer {

    private static final Logger log = LoggerFactory.getLogger(KafkaReportProducer.class);

    /** 异步发送等待上限，防止极端情况下线程堆积 */
    private static final int SEND_TIMEOUT_SECONDS = 3;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    /**
     * 发送面试报告生成事件
     * <p>
     * 使用 @Async 在独立线程中执行，HTTP 主线程立即返回，不受 Kafka metadata 等待影响。
     *
     * @param sessionId 面试会话 ID
     * @param userId    用户 ID
     */
    @Async
    public void sendInterviewReportEvent(Long sessionId, Long userId) {
        try {
            ObjectNode message = objectMapper.createObjectNode();
            message.put("sessionId", sessionId);
            message.put("userId", userId);
            message.put("timestamp", System.currentTimeMillis());

            String payload = objectMapper.writeValueAsString(message);

            // 异步发送 + 超时等待，失败不抛异常，不阻塞 HTTP 响应
            kafkaTemplate.send(InterviewKafkaConfig.REPORT_TOPIC,
                            String.valueOf(sessionId), payload)
                    .whenComplete((SendResult<String, String> result, Throwable ex) -> {
                        if (ex != null) {
                            log.warn("Kafka 报告事件发送失败(已降级): sessionId={}, error={}",
                                    sessionId, ex.getMessage());
                        } else {
                            log.info("面试报告事件已发送到 Kafka: sessionId={}, userId={}, offset={}",
                                    sessionId, userId, result.getRecordMetadata().offset());
                        }
                    })
                    .orTimeout(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .exceptionally(ex -> {
                        log.warn("Kafka 报告事件发送超时(已降级): sessionId={}, error={}",
                                sessionId, ex.getMessage());
                        return null;
                    });

        } catch (Exception e) {
            log.error("Kafka 消息发送失败(已降级): sessionId={}", sessionId, e);
        }
    }
}
