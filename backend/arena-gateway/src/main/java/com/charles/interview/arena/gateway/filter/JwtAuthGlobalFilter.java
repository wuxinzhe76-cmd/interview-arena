package com.charles.interview.arena.gateway.filter;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import javax.crypto.SecretKey;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * 网关统一鉴权过滤器
 * <p>
 * 1. 白名单放行（登录/注册/公开题目浏览等）
 * 2. 解析 JWT + Redis 白名单校验（与 auth 服务签发口径一致：access:{userId}）
 * 3. 校验通过后注入可信内部头 X-User-Id / X-Trace-Id，并剥离外部伪造的同名头
 * <p>
 * 下游 Java 服务仍保留 JwtInterceptor 做二次校验（MVP 双保险），
 * Python 服务直接信任 X-User-Id。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    private final ReactiveStringRedisTemplate redisTemplate;

    /** 与 arena-common JwtUtil 保持一致的签名密钥 */
    private static final String SECRET = "interview-arena-secret-key-must-be-at-least-32-characters-long";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes());

    private static final List<String> WHITE_LIST = List.of(
            "/api/user/register",
            "/api/user/login",
            "/api/user/refresh",
            "/api/health",
            "/swagger-ui",
            "/v3/api-docs",
            "/api/question/list/page/vo",
            "/api/question/get/vo",
            "/api/questionBank/list/page/vo",
            "/api/questionBank/get/vo",
            "/api/rag/suggest"
    );

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // DeepTutor 统一通道已由 DeepTutorSsoGatewayFilter(-110) 完成 Cookie + Redis 会话校验
        if (Boolean.TRUE.equals(exchange.getAttribute(DeepTutorSsoGatewayFilter.ATTR_DEEPTUTOR_AUTHED))) {
            return chain.filter(exchange);
        }

        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();

        // TraceId：没有就生成，全链路透传
        String traceId = request.getHeaders().getFirst("X-Trace-Id");
        if (traceId == null || traceId.isEmpty()) {
            traceId = UUID.randomUUID().toString().replace("-", "");
        }
        final String finalTraceId = traceId;

        // 剥离外部伪造的内部头，再注入可信值
        ServerHttpRequest.Builder mutated = request.mutate()
                .headers(h -> {
                    h.remove("X-User-Id");
                    h.remove("X-User-Roles");
                })
                .header("X-Trace-Id", finalTraceId);

        boolean whiteListed = WHITE_LIST.stream().anyMatch(path::startsWith);
        if (whiteListed) {
            // 公开接口可选登录态：带有效 token 也注入 userId（个性化字段用）
            String token = extractToken(request);
            if (token != null) {
                Claims claims = parse(token);
                if (claims != null && "access".equals(claims.get("type"))) {
                    String userId = claims.getSubject();
                    return redisTemplate.opsForValue().get("access:" + userId)
                            .defaultIfEmpty("")
                            .flatMap(stored -> {
                                ServerHttpRequest.Builder b = mutated.header("X-Trace-Id", finalTraceId);
                                if (token.equals(stored)) {
                                    b.header("X-User-Id", userId);
                                }
                                return chain.filter(exchange.mutate().request(b.build()).build());
                            });
                }
            }
            return chain.filter(exchange.mutate().request(mutated.build()).build());
        }

        String token = extractToken(request);
        if (token == null) {
            return unauthorized(exchange, "未提供 token");
        }
        Claims claims = parse(token);
        if (claims == null || !"access".equals(claims.get("type"))) {
            return unauthorized(exchange, "token 无效或已过期");
        }
        String userId = claims.getSubject();
        return redisTemplate.opsForValue().get("access:" + userId)
                .defaultIfEmpty("")
                .flatMap(stored -> {
                    if (!token.equals(stored)) {
                        return unauthorized(exchange, "token 已失效，请重新登录");
                    }
                    ServerHttpRequest authed = mutated
                            .header("X-User-Id", userId)
                            .build();
                    return chain.filter(exchange.mutate().request(authed).build());
                });
    }

    private String extractToken(ServerHttpRequest request) {
        String token = request.getHeaders().getFirst("Authorization");
        if (token != null && token.startsWith("Bearer ")) {
            token = token.substring(7);
        }
        return (token == null || token.isEmpty()) ? null : token;
    }

    private Claims parse(String token) {
        try {
            return Jwts.parser().verifyWith(KEY).build()
                    .parseSignedClaims(token).getPayload();
        } catch (Exception e) {
            return null;
        }
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"code\":40100,\"data\":null,\"message\":\"" + message + "\"}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        // 在路由转发前执行，优先级高于大部分内置过滤器
        return -100;
    }
}
