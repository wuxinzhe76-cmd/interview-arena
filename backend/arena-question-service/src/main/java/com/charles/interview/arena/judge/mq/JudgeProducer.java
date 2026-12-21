package com.charles.interview.arena.judge.mq;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 判题消息生产者（Kafka 版）
 * Controller 提交代码后调用，发送 submissionId 到 arena.judge.submit。
 * 只发 ID 字符串，消费者自己查数据库，消息体小且幂等。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JudgeProducer {

    private final KafkaTemplate<Object, Object> kafkaTemplate;

    /**
     * 发送判题消息
     * @param submissionId 提交记录ID
     */
    public void sendJudgeMessage(Long submissionId) {
        kafkaTemplate.send(JudgeMqConfig.JUDGE_TOPIC,
                        String.valueOf(submissionId), String.valueOf(submissionId))
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        log.error("判题消息发送失败, submissionId={}", submissionId, ex);
                    } else {
                        log.info("判题消息已发送, submissionId={}, offset={}",
                                submissionId, result.getRecordMetadata().offset());
                    }
                });
    }
}
