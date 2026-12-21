package com.charles.interview.arena.agent.observability;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;

/**
 * 异步批量上报器（对应 Python SDK 的 AsyncBatchUploader）
 * <p>
 * 协议：POST {backendUrl}/api/v1/collect，body 为 Collector 的蛇形字段列表。
 * <p>
 * 设计原则：
 * - 有界队列：满则丢弃，绝不让可观测性拖垮业务；
 * - 定时批量：默认 500ms 一批；
 * - 失败即丢弃：不无限重试、不回灌队列，避免内存膨胀；
 * - 不阻塞业务线程。
 */
@Component
@RequiredArgsConstructor
public class AsyncBatchUploader {

    private static final Logger log = LoggerFactory.getLogger(AsyncBatchUploader.class);

    private final ObservabilityProperties properties;

    private final RestClient.Builder restClientBuilder;

    private BlockingQueue<Map<String, Object>> buffer;
    private ScheduledExecutorService scheduler;
    private RestClient restClient;
    private final AtomicLong dropped = new AtomicLong();

    @PostConstruct
    public void init() {
        if (!properties.isEnabled()) {
            log.info("Agent-Insight 上报器未启用（observability.enabled=false）");
            return;
        }
        int capacity = Math.max(100, properties.getQueueCapacity());
        buffer = new ArrayBlockingQueue<>(capacity);
        restClient = restClientBuilder.build();
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "agent-insight-uploader");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::flushSafely,
                properties.getFlushIntervalMs(), properties.getFlushIntervalMs(), TimeUnit.MILLISECONDS);
        log.info("Agent-Insight 上报器启动: endpoint={}, batch={}, interval={}ms, capacity={}",
                collectUrl(), properties.getBatchSize(), properties.getFlushIntervalMs(), capacity);
    }

    @PreDestroy
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
        flushSafely();
        if (buffer != null) {
            log.info("Agent-Insight 上报器关闭: 剩余未发送={}, 累计丢弃={}", buffer.size(), dropped.get());
        }
    }

    /**
     * 入队；队列满时直接丢弃，保证业务线程不被阻塞
     */
    public void enqueue(Map<String, Object> payload) {
        if (buffer == null || payload == null) {
            return;
        }
        if (!buffer.offer(payload)) {
            long count = dropped.incrementAndGet();
            if (count % 1000 == 1) {
                log.warn("Agent-Insight 队列已满，已累计丢弃 {} 条埋点", count);
            }
        }
    }

    private void flushSafely() {
        try {
            flush();
        } catch (Exception e) {
            log.warn("Agent-Insight 上报异常: {}", e.getMessage());
        }
    }

    private void flush() {
        if (buffer == null || buffer.isEmpty()) {
            return;
        }
        int batchSize = Math.max(1, properties.getBatchSize());
        List<Map<String, Object>> batch = new ArrayList<>(batchSize);
        buffer.drainTo(batch, batchSize);
        if (batch.isEmpty()) {
            return;
        }
        try {
            restClient.post()
                    .uri(collectUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(batch)
                    .retrieve()
                    .toBodilessEntity();
            log.debug("Agent-Insight 上报成功: count={}", batch.size());
        } catch (Exception e) {
            // 失败即丢弃，避免把可观测性故障放大成业务内存问题
            log.warn("Agent-Insight 上报失败，丢弃 {} 条: {}", batch.size(), e.getMessage());
        }
    }

    private String collectUrl() {
        String base = properties.getBackendUrl() == null ? "" : properties.getBackendUrl();
        return base.replaceAll("/+$", "") + "/api/v1/collect";
    }
}
