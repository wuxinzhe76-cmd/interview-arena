package com.charles.interview.arena.agent.observability;

import java.util.LinkedHashMap;
import java.util.Map;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;

import com.charles.interview.arena.agent.tool.api.ToolInput;
import com.charles.interview.arena.agent.tool.api.ToolResult;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 工具调用埋点切面
 * <p>
 * 对应 Python SDK 的 @tool_sdk.instrument()：
 * 在 ToolExecutor.execute 前后自动记录工具名、输入、输出、耗时、状态。
 * <p>
 * 因为所有工具都经过 ToolExecutor 这一个入口，所以不需要给每个工具加注解。
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class ToolObservabilityAspect {

    private final ObservabilityService observability;
    private final ObservabilityProperties properties;

    @Around("execution(* com.charles.interview.arena.agent.tool.api.ToolExecutor.execute(..))")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        if (!properties.isEnabled()) {
            return joinPoint.proceed();
        }

        Object[] args = joinPoint.getArgs();
        String toolName = args.length > 0 ? String.valueOf(args[0]) : "unknown";
        ToolInput input = args.length > 1 && args[1] instanceof ToolInput ti ? ti : null;

        TraceSpan span = observability.startSpan("tool:" + toolName, "TOOL");
        long start = System.currentTimeMillis();
        String inputJson = observability.toJson(input);

        try {
            ToolResult result = (ToolResult) joinPoint.proceed();
            long durationMs = System.currentTimeMillis() - start;
            boolean success = result != null && result.isSuccess();
            String status = success ? "success" : "error";
            String error = success ? "" : (result != null ? result.getErrorMessage() : "empty result");
            String outputJson = observability.toJson(result != null ? result.getData() : null);

            observability.endSpan(span, success ? "SUCCESS" : "FAILURE",
                    attributes(toolName, inputJson, outputJson, durationMs, error));
            observability.recordToolCall(span, toolName, resolveToolType(toolName),
                    inputJson, outputJson, durationMs, status, error);
            return result;

        } catch (Throwable e) {
            long durationMs = System.currentTimeMillis() - start;
            String error = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            observability.endSpan(span, "FAILURE",
                    attributes(toolName, inputJson, "", durationMs, error));
            observability.recordToolCall(span, toolName, resolveToolType(toolName),
                    inputJson, "", durationMs, "error", error);
            throw e;
        }
    }

    private Map<String, Object> attributes(String toolName, String input, String output,
                                           long durationMs, String error) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("tool_name", toolName);
        // 链路展示只关心有用的内容：工具入参与结果
        attrs.put("input", input);
        attrs.put("output", output);
        attrs.put("duration_ms", durationMs);
        if (error != null && !error.isEmpty()) {
            attrs.put("error", error);
        }
        return attrs;
    }

    private String resolveToolType(String toolName) {
        String name = toolName == null ? "" : toolName.toLowerCase();
        if (name.contains("retrieve") || name.contains("rag") || name.contains("knowledge")) {
            return "rag";
        }
        if (name.contains("websearch") || name.contains("mcp")) {
            return "mcp";
        }
        return "generic";
    }
}
