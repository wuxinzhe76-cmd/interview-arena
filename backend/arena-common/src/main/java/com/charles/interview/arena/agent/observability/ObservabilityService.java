package com.charles.interview.arena.agent.observability;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 可观测性服务门面（对应 Python SDK 的 TraceAPI + ToolSDK）
 * <p>
 * 业务层只依赖本类，不直接接触上报细节。
 * 所有方法内部都做 fail-open：埋点异常不会影响业务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ObservabilityService {

    private final ObservabilityProperties properties;
    private final AsyncBatchUploader uploader;
    private final ObjectMapper objectMapper;

    // ==================== Trace / Span ====================

    public TraceSpan startTrace(String name) {
        return TraceContext.startTrace(name, "HTTP");
    }

    public TraceSpan startSpan(String name, String kind) {
        return TraceContext.startSpan(name, kind);
    }

    public String currentTraceId() {
        return TraceContext.currentTraceId();
    }

    /**
     * 结束 Span 并上报一条 trace 数据
     */
    public void endSpan(TraceSpan span, String status, Map<String, Object> attributes) {
        if (span == null) {
            return;
        }
        TraceContext.finish(span);
        if (!properties.isEnabled()) {
            return;
        }
        try {
            uploader.enqueue(span.toTracePayload(System.currentTimeMillis(), status, sanitize(attributes)));
        } catch (Exception e) {
            log.debug("上报 trace 失败: {}", e.getMessage());
        }
    }

    // ==================== Tool ====================

    /**
     * 上报 tool_call 数据
     *
     * @param status success / error
     */
    public void recordToolCall(TraceSpan span, String toolName, String toolType,
                               String inputData, String outputData, long durationMs,
                               String status, String error) {
        if (!properties.isEnabled() || span == null) {
            return;
        }
        try {
            Map<String, Object> payload = basePayload(span, "tool_call");
            payload.put("tool_name", toolName);
            payload.put("tool_type", toolType);
            payload.put("input_data", truncate(inputData));
            payload.put("output_data", truncate(outputData));
            payload.put("duration_ms", durationMs);
            payload.put("status", status);
            payload.put("error", error == null ? "" : truncate(error));
            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("tool_subtype", toolType);
            attrs.put("service", properties.getServiceName());
            payload.put("attributes", attrs);
            uploader.enqueue(payload);
        } catch (Exception e) {
            log.debug("上报 tool_call 失败: {}", e.getMessage());
        }
    }

    // ==================== LLM ====================

    /**
     * 上报 llm_metrics 数据
     */
    public void recordLlmMetrics(TraceSpan span, String model, String provider,
                                 long prefillMs, long decodeMs, int inputTokens,
                                 int outputTokens, double tps) {
        if (!properties.isEnabled() || span == null) {
            return;
        }
        try {
            Map<String, Object> payload = basePayload(span, "llm_metrics");
            payload.put("model_name", model == null ? "unknown" : model);
            payload.put("provider", provider == null ? "" : provider);
            payload.put("prefill_ms", prefillMs);
            payload.put("decode_ms", decodeMs);
            payload.put("input_tokens", inputTokens);
            payload.put("output_tokens", outputTokens);
            payload.put("tps", tps);
            uploader.enqueue(payload);
        } catch (Exception e) {
            log.debug("上报 llm_metrics 失败: {}", e.getMessage());
        }
    }

    /**
     * 上报 prompt / response 回放数据
     */
    public void recordPrompt(TraceSpan span, String model, String prompt, String response,
                             int inputTokens, int outputTokens, long latencyMs,
                             boolean stream, String status, String error) {
        if (!properties.isEnabled() || span == null) {
            return;
        }
        try {
            Map<String, Object> payload = basePayload(span, "prompt");
            payload.put("model_name", model == null ? "unknown" : model);
            payload.put("prompt", truncate(prompt));
            payload.put("response", truncate(response));
            payload.put("input_tokens", inputTokens);
            payload.put("output_tokens", outputTokens);
            payload.put("latency_ms", latencyMs);
            payload.put("stream", stream);
            payload.put("status", status == null ? "success" : status);
            payload.put("error", error == null ? "" : truncate(error));
            uploader.enqueue(payload);
        } catch (Exception e) {
            log.debug("上报 prompt 失败: {}", e.getMessage());
        }
    }

    // ==================== Session ====================

    /**
     * 上报一场面试的汇总 Session（P1 阶段使用）
     */
    public void recordSession(String sessionId, String traceId, String agentName,
                              String userInput, String finalResponse, int totalSpans,
                              int totalTokens, long durationMs, String status) {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("span_type", "session");
            payload.put("session_id", sessionId);
            payload.put("trace_id", traceId);
            payload.put("agent_name", agentName);
            payload.put("user_input", truncate(userInput));
            payload.put("final_response", truncate(finalResponse));
            payload.put("total_spans", totalSpans);
            payload.put("total_tokens", totalTokens);
            payload.put("total_cost_usd", 0);
            payload.put("duration_ms", durationMs);
            payload.put("status", status == null ? "completed" : status);
            uploader.enqueue(payload);
        } catch (Exception e) {
            log.debug("上报 session 失败: {}", e.getMessage());
        }
    }

    // ==================== 工具方法 ====================

    /**
     * 安全序列化：失败返回字符串形式，并截断
     */
    public String toJson(Object value) {
        if (value == null) {
            return "{}";
        }
        try {
            return truncate(objectMapper.writeValueAsString(value));
        } catch (Exception e) {
            return truncate(String.valueOf(value));
        }
    }

    private Map<String, Object> basePayload(TraceSpan span, String spanType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("span_type", spanType);
        payload.put("trace_id", span.getTraceId());
        payload.put("span_id", span.getSpanId());
        return payload;
    }

    private Map<String, Object> sanitize(Map<String, Object> attributes) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (attributes == null) {
            return result;
        }
        attributes.forEach((k, v) -> {
            if (v == null) {
                result.put(k, "");
            } else if (v instanceof String s) {
                // 链路里可能带 Prompt / Tool 输出等长文本，入库前统一截断
                result.put(k, truncate(s));
            } else if (v instanceof Number || v instanceof Boolean) {
                result.put(k, v);
            } else {
                result.put(k, truncate(String.valueOf(v)));
            }
        });
        result.putIfAbsent("service", properties.getServiceName());
        return result;
    }

    private String truncate(String text) {
        if (text == null) {
            return "";
        }
        int max = Math.max(200, properties.getMaxTextLength());
        return text.length() <= max ? text : text.substring(0, max) + "...(truncated)";
    }
}
