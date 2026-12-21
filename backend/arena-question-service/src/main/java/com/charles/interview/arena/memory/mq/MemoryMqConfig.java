package com.charles.interview.arena.memory.mq;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * 记忆抽取 Kafka 配置（原 RabbitMQ memory.exchange → memory.extract.queue 迁移而来）
 * <p>
 * topic: arena.memory.extract。原死信队列 memory.extract.dlq 由
 * 消费者侧 @RetryableTopic 的 DLT（arena.memory.extract-dlt）替代。
 */
@Configuration
public class MemoryMqConfig {

    public static final String EXTRACT_TOPIC = "arena.memory.extract";

    @Bean
    public NewTopic memoryExtractTopic() {
        return TopicBuilder.name(EXTRACT_TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }
}
