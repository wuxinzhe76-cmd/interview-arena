package com.charles.interview.arena.agent.observability;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次 Span 的运行时上下文
 * <p>
 * 对应 Python SDK 的 SpanData：包含 trace_id / span_id / parent_span_id、
 * 名称、类型、开始时间，最终转换成 Agent-Insight Collector 的 snake_case 协议。
 */
public class TraceSpan {

    private final String traceId;
    private final String spanId;
    private final String parentSpanId;
    private final String name;
    private final String kind;
    private final long startTimeMs;
    private final Map<String, Object> attributes = new LinkedHashMap<>();

    public TraceSpan(String traceId, String spanId, String parentSpanId,
                     String name, String kind, long startTimeMs) {
        this.traceId = traceId;
        this.spanId = spanId;
        this.parentSpanId = parentSpanId;
        this.name = name;
        this.kind = kind;
        this.startTimeMs = startTimeMs;
    }

    public String getTraceId() {
        return traceId;
    }

    public String getSpanId() {
        return spanId;
    }

    public String getParentSpanId() {
        return parentSpanId;
    }

    public String getName() {
        return name;
    }

    public String getKind() {
        return kind;
    }

    public long getStartTimeMs() {
        return startTimeMs;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    /**
     * 转换成 Collector 的 trace 类型 payload
     */
    public Map<String, Object> toTracePayload(long endTimeMs, String status,
                                              Map<String, Object> extraAttributes) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("trace_id", traceId);
        payload.put("span_id", spanId);
        payload.put("parent_span_id", parentSpanId == null ? "" : parentSpanId);
        payload.put("name", name);
        payload.put("span_type", "trace");
        payload.put("start_time", iso(startTimeMs));
        payload.put("end_time", iso(endTimeMs));
        payload.put("status", status);

        Map<String, Object> attrs = new LinkedHashMap<>(attributes);
        if (extraAttributes != null) {
            attrs.putAll(extraAttributes);
        }
        attrs.putIfAbsent("kind", kind);
        payload.put("attributes", attrs);
        return payload;
    }

    public static String iso(long epochMs) {
        return Instant.ofEpochMilli(epochMs).toString();
    }
}
