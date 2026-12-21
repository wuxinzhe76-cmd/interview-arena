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
 * 统一 X-Client-Type 口径：web / app / wechat_mp。
 * 1. 剥离外部伪造值，归一化后注入可信内部头，下游微服务端无关地读取
 * 2. 非法/缺失值默认 web
 * 3. 响应头回写 X-Client-Type，便于前端/日志按端区分
 * <p>
 * 后续按端差异化（响应裁剪/分页默认值/Token 刷新策略）在此基础上扩展。
 */
@Component
public class ClientTypeGlobalFilter implements GlobalFilter, Ordered {

    private static final String HEADER = "X-Client-Type";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String raw = exchange.getRequest().getHeaders().getFirst(HEADER);
        String clientType = normalize(raw);

        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(h -> h.set(HEADER, clientType))
                .build();
        exchange.getResponse().getHeaders().set(HEADER, clientType);
        return chain.filter(exchange.mutate().request(request).build());
    }

    private String normalize(String raw) {
        if (raw == null) return "web";
        return switch (raw.toLowerCase()) {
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
