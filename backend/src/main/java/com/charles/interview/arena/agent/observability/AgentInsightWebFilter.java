package com.charles.interview.arena.agent.observability;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

/**
 * 请求级 Trace 过滤器
 * <p>
 * 每个 HTTP 请求创建一个根 Span，响应头返回 X-Trace-Id，
 * 供前端、日志和 Dashboard 关联同一条链路。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class AgentInsightWebFilter extends OncePerRequestFilter {

    private final ObservabilityService observability;
    private final ObservabilityProperties properties;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!properties.isEnabled() || shouldSkip(request.getRequestURI())) {
            filterChain.doFilter(request, response);
            return;
        }

        TraceSpan span = observability.startTrace(request.getMethod() + " " + request.getRequestURI());
        response.setHeader("X-Trace-Id", span.getTraceId());

        int status = 200;
        try {
            filterChain.doFilter(request, response);
            status = response.getStatus();
        } catch (ServletException | IOException e) {
            status = 500;
            throw e;
        } catch (RuntimeException e) {
            status = 500;
            throw e;
        } finally {
            Map<String, Object> attributes = new LinkedHashMap<>();
            attributes.put("http_method", request.getMethod());
            attributes.put("http_path", request.getRequestURI());
            attributes.put("http_status", status);
            attributes.put("duration_ms", System.currentTimeMillis() - span.getStartTimeMs());
            observability.endSpan(span, status < 400 ? "SUCCESS" : "FAILURE", attributes);
            // 请求结束强制清理，避免 Tomcat 线程复用导致 trace 串线
            TraceContext.clear();
        }
    }

    private boolean shouldSkip(String path) {
        return path == null
                || path.startsWith("/api/health")
                || path.startsWith("/actuator")
                || path.startsWith("/agent-api")
                || path.startsWith("/error");
    }
}
