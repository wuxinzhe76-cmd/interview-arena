package com.charles.interview.arena.judge.mq;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * 判题 Kafka 配置（原 RabbitMQ judge.queue 迁移而来）
 * <p>
 * topic: arena.judge.submit，3 分区。
 * 重试与死信由消费者侧 @RetryableTopic 自动创建阶梯重试 topic + DLT。
 */
@Configuration
public class JudgeMqConfig {

    public static final String JUDGE_TOPIC = "arena.judge.submit";

    @Bean
    public NewTopic judgeTopic() {
        return TopicBuilder.name(JUDGE_TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }
}
