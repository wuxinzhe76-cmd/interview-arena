package com.charles.interview.arena.agent.observability;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.charles.interview.arena.agent.rag.model.RagChatResponse;
import com.charles.interview.arena.model.dto.interview.InterviewAnswerDTO;
import com.charles.interview.arena.model.dto.interview.InterviewStartDTO;
import com.charles.interview.arena.model.vo.InterviewAnswerVO;
import com.charles.interview.arena.model.vo.InterviewStartVO;
import com.charles.interview.arena.model.vo.QuickAskResponse;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 用户 Query 级链路切面
 * <p>
 * 链路语义：一次用户 Query = 一条 Trace，而不是一次 HTTP 请求。
 * 只拦截真正产生 Agent 行为的入口：
 * <ul>
 *   <li>面试开始（用户发起一场面试）</li>
 *   <li>面试回答（用户提交一轮回答）</li>
 *   <li>RAG 问答</li>
 *   <li>QuickAsk 询问</li>
 * </ul>
 * 登录、注册、题库浏览等普通请求不埋点，避免无意义的空链路。
 * <p>
 * 根 Span 会记录该次 Query 的输入（用户 query / 参数）与输出（AI 回复），
 * 内部的 LLM / Tool Span 通过 TraceContext 自动挂成子节点。
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class QueryTraceAspect {

    private final ObservabilityService observability;
    private final ObservabilityProperties properties;

    // ==================== 面试：开始 ====================

    @Around("execution(* com.charles.interview.arena.agent.orchestration.interviewer.InterviewOrchestrator.startInterview(..))")
    public Object traceInterviewStart(ProceedingJoinPoint pjp) throws Throwable {
        InterviewStartDTO dto = argsOf(pjp, 0, InterviewStartDTO.class);
        Map<String, Object> input = new LinkedHashMap<>();
        if (dto != null) {
            input.put("mode", dto.getMode());
            input.put("bankId", dto.getBankId());
        }
        return trace("query:interview_start", pjp,
                observability.toJson(input),
                result -> result instanceof InterviewStartVO vo ? vo.getOpeningQuestion() : "");
    }

    // ==================== 面试：回答 ====================

    @Around("execution(* com.charles.interview.arena.agent.orchestration.interviewer.InterviewOrchestrator.answerInterview(..))")
    public Object traceInterviewAnswer(ProceedingJoinPoint pjp) throws Throwable {
        InterviewAnswerDTO dto = argsOf(pjp, 0, InterviewAnswerDTO.class);
        Map<String, Object> input = new LinkedHashMap<>();
        if (dto != null) {
            input.put("sessionId", dto.getSessionId());
            input.put("answer", dto.getAnswer());
        }
        return trace("query:interview_answer", pjp,
                observability.toJson(input),
                result -> result instanceof InterviewAnswerVO vo ? vo.getReplyToUser() : "");
    }

    // ==================== RAG 问答 ====================

    @Around("execution(* com.charles.interview.arena.agent.rag.service.RagService.ragChat(..))")
    public Object traceRagChat(ProceedingJoinPoint pjp) throws Throwable {
        String userMessage = argsOf(pjp, 0, String.class);
        return trace("query:rag_chat", pjp,
                userMessage == null ? "" : userMessage,
                result -> result instanceof RagChatResponse resp ? resp.getAnswer() : "");
    }

    // ==================== QuickAsk 询问 ====================

    @Around("execution(* com.charles.interview.arena.agent.orchestration.ask.QuickAskService.quickAsk(..))")
    public Object traceQuickAsk(ProceedingJoinPoint pjp) throws Throwable {
        String query = argsOf(pjp, 1, String.class);
        return trace("query:quick_ask", pjp,
                query == null ? "" : query,
                result -> result instanceof QuickAskResponse resp ? resp.getAnswer() : "");
    }

    // ==================== 通用链路逻辑 ====================

    /**
     * 如果当前线程没有链路，就以本次 Query 为根建一条链路；
     * 已有链路（嵌套调用）则直接透传，避免重复建链。
     */
    private Object trace(String name, ProceedingJoinPoint pjp, String input,
                         Function<Object, String> outputFn) throws Throwable {
        if (!properties.isEnabled() || TraceContext.current() != null) {
            return pjp.proceed();
        }

        TraceSpan span = observability.startTrace(name);
        exposeTraceId(span.getTraceId());
        long start = System.currentTimeMillis();

        try {
            Object result = pjp.proceed();
            Map<String, Object> attrs = baseAttributes(input, outputFn.apply(result),
                    System.currentTimeMillis() - start);
            observability.endSpan(span, "SUCCESS", attrs);
            return result;
        } catch (Throwable e) {
            Map<String, Object> attrs = baseAttributes(input, "",
                    System.currentTimeMillis() - start);
            attrs.put("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            observability.endSpan(span, "FAILURE", attrs);
            throw e;
        } finally {
            // Query 结束清理线程上下文，避免线程池复用导致链路串线
            TraceContext.clear();
        }
    }

    /** 根 Span 只保留有价值的输入输出与耗时 */
    private Map<String, Object> baseAttributes(String input, String output, long durationMs) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("input", input == null ? "" : input);
        attrs.put("output", output == null ? "" : output);
        attrs.put("duration_ms", durationMs);
        return attrs;
    }

    /** 把 trace_id 回写到响应头，方便前端/日志关联同一条链路 */
    private void exposeTraceId(String traceId) {
        try {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
                HttpServletResponse response = attrs.getResponse();
                if (response != null) {
                    response.setHeader("X-Trace-Id", traceId);
                }
            }
        } catch (Exception e) {
            log.debug("暴露 X-Trace-Id 失败: {}", e.getMessage());
        }
    }

    private <T> T argsOf(ProceedingJoinPoint pjp, int index, Class<T> type) {
        Object[] args = pjp.getArgs();
        if (index < args.length && type.isInstance(args[index])) {
            return type.cast(args[index]);
        }
        return null;
    }
}
