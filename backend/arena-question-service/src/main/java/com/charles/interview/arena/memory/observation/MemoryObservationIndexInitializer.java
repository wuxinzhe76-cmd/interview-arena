package com.charles.interview.arena.memory.observation;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 记忆观察索引初始化（ADD-only 流水索引，永不覆盖永不删除）
 * <p>
 * 启动时若索引不存在则按 mapping 创建；必须显式建索引，
 * 否则 ES 自动建索引会丢 IK 分词器与 dense_vector 定义。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemoryObservationIndexInitializer {

    public static final String INDEX = "interview_memory_observation";

    private final ElasticsearchClient esClient;

    @EventListener(ApplicationReadyEvent.class)
    public void ensureIndex() {
        try {
            boolean exists = esClient.indices().exists(e -> e.index(INDEX)).value();
            if (exists) {
                return;
            }
            String mapping = new String(
                    new ClassPathResource("elasticsearch/memory-observation-mapping.json")
                            .getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            esClient.indices().create(c -> c.index(INDEX).withJson(new StringReader(mapping)));
            log.info("记忆观察索引已创建: {}", INDEX);
        } catch (Exception e) {
            // ES 暂不可用不阻断启动；消费者写入时会报错进死信，可人工补建
            log.warn("记忆观察索引创建失败（不阻断启动）: {}", e.getMessage());
        }
    }
}
