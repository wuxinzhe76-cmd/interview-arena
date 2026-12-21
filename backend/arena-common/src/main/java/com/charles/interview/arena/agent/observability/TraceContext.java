package com.charles.interview.arena.agent.observability;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

/**
 * 线程级 Trace 上下文（栈式）
 * <p>
 * 与旧实现相比：
 * - 用 Deque 保存嵌套 Span，子 Span 结束后自动回到父 Span；
 * - 支持一次 HTTP 请求内串起 Tool / LLM 子调用；
 * - 请求结束时清理 ThreadLocal，避免线程池复用导致串链路。
 */
public final class TraceContext {

    private static final ThreadLocal<Deque<TraceSpan>> STACK =
            ThreadLocal.withInitial(ArrayDeque::new);

    private TraceContext() {
    }

    /** 开始一次根 Trace */
    public static TraceSpan startTrace(String name, String kind) {
        TraceSpan span = new TraceSpan(newId(), newId(), null, name, kind, System.currentTimeMillis());
        STACK.get().push(span);
        return span;
    }

    /** 开始一个子 Span（自动挂到当前 Span 下） */
    public static TraceSpan startSpan(String name, String kind) {
        TraceSpan parent = current();
        String traceId = parent != null ? parent.getTraceId() : newId();
        String parentSpanId = parent != null ? parent.getSpanId() : null;
        TraceSpan span = new TraceSpan(traceId, newId(), parentSpanId, name, kind, System.currentTimeMillis());
        STACK.get().push(span);
        return span;
    }

    /** 当前栈顶 Span */
    public static TraceSpan current() {
        Deque<TraceSpan> stack = STACK.get();
        return stack.peek();
    }

    /** 当前 trace_id（没有上下文时返回 null） */
    public static String currentTraceId() {
        TraceSpan span = current();
        return span != null ? span.getTraceId() : null;
    }

    /**
     * 结束指定 Span。
     * 从栈中移除该 Span（允许异步线程导致非严格 LIFO）。
     */
    public static void finish(TraceSpan span) {
        if (span == null) {
            return;
        }
        Deque<TraceSpan> stack = STACK.get();
        stack.removeLastOccurrence(span);
        if (stack.isEmpty()) {
            STACK.remove();
        }
    }

    /** 请求结束时强制清理，避免线程复用串数据 */
    public static void clear() {
        STACK.remove();
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
