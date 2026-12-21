package com.charles.interview.arena.judge.mq;

import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

import com.charles.interview.arena.judge.enums.JudgeStatus;
import com.charles.interview.arena.judge.service.JudgeService;
import com.charles.interview.arena.judge.service.SubmissionService;
import com.charles.interview.arena.model.entity.Submission;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 判题消息消费者（Kafka 版）
 * <p>
 * 监听 arena.judge.submit，异步执行判题。
 * 失败走 @RetryableTopic 阶梯重试（2s→4s→8s，共 3 次），
 * 重试耗尽进 DLT，由 @DltHandler 把提交标记为 RUNTIME_ERROR，
 * 替代原 RabbitMQ 手动 ACK + 死信队列方案。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JudgeConsumer {

    private final JudgeService judgeService;
    private final SubmissionService submissionService;

    @RetryableTopic(
            attempts = "3",
            backoff = @Backoff(delay = 2000, multiplier = 2.0),
            topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE)
    @KafkaListener(topics = JudgeMqConfig.JUDGE_TOPIC, groupId = "arena-judge")
    public void consume(String message) {
        Long submissionId = Long.parseLong(message.trim());
        log.info("收到判题消息, submissionId={}", submissionId);
        judgeService.doJudge(submissionId);
        log.info("判题完成, submissionId={}", submissionId);
    }

    /** 重试耗尽进死信：标记运行错误，人工可排查重放 */
    @DltHandler
    public void handleDlt(String message) {
        Long submissionId = Long.parseLong(message.trim());
        log.error("判题重试耗尽进死信, submissionId={}", submissionId);
        try {
            Submission submission = submissionService.getById(submissionId);
            if (submission != null) {
                submission.setStatus(JudgeStatus.RUNTIME_ERROR.getValue());
                submissionService.updateById(submission);
            }
        } catch (Exception ex) {
            log.error("更新失败状态异常, submissionId={}", submissionId, ex);
        }
    }
}
