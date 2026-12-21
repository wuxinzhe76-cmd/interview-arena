package com.charles.interview.arena.agent.observability;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 可观测性 SDK 配置
 * <p>
 * 开关默认关闭；生产环境通过环境变量开启：
 * OBSERVABILITY_ENABLED=true
 * OBSERVABILITY_BACKEND_URL=http://agent-insight-backend:8000
 */
@Data
@ConfigurationProperties(prefix = "observability")
public class ObservabilityProperties {

    /** 是否启用埋点上报 */
    private boolean enabled = false;

    /** Agent-Insight Collector 地址（不含 /api/v1/collect） */
    private String backendUrl = "http://agent-insight-backend:8000";

    /** 服务名，写入 attributes */
    private String serviceName = "interview-arena";

    /** 单批上报条数 */
    private int batchSize = 50;

    /** 定时刷新间隔（毫秒） */
    private long flushIntervalMs = 500;

    /** 本地缓冲队列容量，满了直接丢弃，避免 OOM */
    private int queueCapacity = 5000;

    /** prompt/response/tool 输入输出的最大字符数 */
    private int maxTextLength = 4000;
}
