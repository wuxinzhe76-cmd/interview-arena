package com.charles.interview.arena.agent.observability;

import java.util.LinkedHashMap;
import java.util.Map;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * LLM 调用埋点切面
 * <p>
 * 对应 Python SDK 的 LLMInterceptor：
 * 在 ChatModel.call(Prompt) 前后取模型名、token 用量、耗时，
 * 自动上报 llm_metrics 与 prompt 两类数据。
 * <p>
 * 只拦截同步 call；流式 stream 在 P1 阶段补充 prefill/decode 细分。
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class LlmObservabilityAspect {

    private final ObservabilityService observability;
    private final ObservabilityProperties properties;

    @Around("execution(* org.springframework.ai.chat.model.ChatModel+.call(org.springframework.ai.chat.prompt.Prompt)) && !bean(primaryChatModel)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        if (!properties.isEnabled()) {
            return joinPoint.proceed();
        }

        Prompt prompt = joinPoint.getArgs().length > 0 && joinPoint.getArgs()[0] instanceof Prompt p ? p : null;
        String promptText = extractPrompt(prompt);

        TraceSpan span = observability.startSpan("llm_call", "LLM");
        long start = System.currentTimeMillis();

        try {
            ChatResponse response = (ChatResponse) joinPoint.proceed();
            long durationMs = System.currentTimeMillis() - start;

            String model = "unknown";
            Usage usage = null;
            if (response != null && response.getMetadata() != null) {
                model = response.getMetadata().getModel() != null ? response.getMetadata().getModel() : "unknown";
                usage = response.getMetadata().getUsage();
            }
            int inputTokens = usage != null && usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
            int outputTokens = usage != null && usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;
            double tps = durationMs > 0 ? outputTokens / (durationMs / 1000.0) : 0.0;
            String responseText = extractResponse(response);

            Map<String, Object> attrs = new LinkedHashMap<>();
            // 链路展示只关心有用的内容：输入 Prompt 与输出 Response
            attrs.put("input", promptText);
            attrs.put("output", responseText);
            attrs.put("model", model);
            attrs.put("provider", providerOf(model));
            attrs.put("input_tokens", inputTokens);
            attrs.put("output_tokens", outputTokens);
            attrs.put("duration_ms", durationMs);

            observability.endSpan(span, "SUCCESS", attrs);
            observability.recordLlmMetrics(span, model, providerOf(model), 0, durationMs,
                    inputTokens, outputTokens, tps);
            observability.recordPrompt(span, model, promptText, responseText,
                    inputTokens, outputTokens, durationMs, false, "success", "");
            return response;

        } catch (Throwable e) {
            long durationMs = System.currentTimeMillis() - start;
            String error = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("input", promptText);
            attrs.put("output", "");
            attrs.put("error", error);
            observability.endSpan(span, "FAILURE", attrs);
            observability.recordPrompt(span, "unknown", promptText, "", 0, 0,
                    durationMs, false, "error", error);
            throw e;
        }
    }

    /**
     * 提取完整 Prompt：System + User。
     * <p>
     * 面试场景的题目信息（抽题结果）放在 System Prompt 里，
     * 只记录 User Message 会丢失【当前题目信息】，因此两者都要记录。
     */
    private String extractPrompt(Prompt prompt) {
        if (prompt == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (prompt.getSystemMessage() != null && prompt.getSystemMessage().getText() != null) {
            sb.append("[SYSTEM]\n").append(prompt.getSystemMessage().getText()).append("\n\n");
        }
        if (prompt.getUserMessage() != null && prompt.getUserMessage().getText() != null) {
            sb.append("[USER]\n").append(prompt.getUserMessage().getText());
        }
        if (sb.length() > 0) {
            return sb.toString();
        }
        return prompt.getContents() != null ? prompt.getContents() : "";
    }

    private String extractResponse(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text != null ? text : "";
    }

    private String providerOf(String model) {
        String m = model == null ? "" : model.toLowerCase();
        if (m.contains("qwen")) {
            return "dashscope";
        }
        if (m.contains("minimax")) {
            return "minimax";
        }
        if (m.contains("deepseek")) {
            return "deepseek";
        }
        return "openai-compatible";
    }
}
