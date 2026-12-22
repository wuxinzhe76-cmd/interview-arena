package com.charles.interview.arena.gateway.filter;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

/**
 * 多端适配过滤器（蓝图 §3.1 终端差异化）
 * <p>
 * 统一 X-Client-Type 口径：web / app / wechat_mp，并注入端型差异化契约头：
 * <ul>
 *   <li>{@code X-Client-Type}: 归一化端型</li>
 *   <li>{@code X-Client-Page-Size}: 默认分页上限（web=20, app/wechat_mp=10，节省移动端流量）</li>
 *   <li>{@code X-Client-Compact}: 响应精简模式标识（web=false, 移动端=true）</li>
 * </ul>
 * 先剥离外部伪造值再注入可信内部头，下游微服务保持端无关。
 */
@Component
public class ClientTypeGlobalFilter implements GlobalFilter, Ordered {

    public static final String HEADER_CLIENT_TYPE = "X-Client-Type";
    public static final String HEADER_PAGE_SIZE = "X-Client-Page-Size";
    public static final String HEADER_COMPACT = "X-Client-Compact";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String raw = exchange.getRequest().getHeaders().getFirst(HEADER_CLIENT_TYPE);
        String clientType = normalize(raw);
        boolean compact = !"web".equals(clientType);
        String defaultPageSize = compact ? "10" : "20";

        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(h -> {
                    h.remove(HEADER_PAGE_SIZE);
                    h.remove(HEADER_COMPACT);
                    h.set(HEADER_CLIENT_TYPE, clientType);
                    h.set(HEADER_PAGE_SIZE, defaultPageSize);
                    h.set(HEADER_COMPACT, String.valueOf(compact));
                })
                .build();
        exchange.getResponse().getHeaders().set(HEADER_CLIENT_TYPE, clientType);
        return chain.filter(exchange.mutate().request(request).build());
    }

    public String normalize(String raw) {
        if (raw == null) return "web";
        return switch (raw.trim().toLowerCase()) {
            case "app", "android", "ios" -> "app";
            case "wechat_mp", "mp", "miniprogram" -> "wechat_mp";
            default -> "web";
        };
    }

    @Override
    public int getOrder() {
        // 在 JWT 鉴权（-100）之后执行
        return -90;
    }
}
