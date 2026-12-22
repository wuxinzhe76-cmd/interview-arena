package com.charles.interview.arena.gateway.filter;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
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

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * 网关 IP 黑白名单访问控制过滤器（Order = -200，位于 JWT 鉴权之前）
 * <p>
 * 工业级两层名单体系：
 * <ol>
 *   <li>白名单（静态配置 + Redis Set {@code gateway:ip:whitelist}）：优先放行并注入可信头 {@code X-Gateway-Whitelisted=true}</li>
 *   <li>黑名单（静态配置 + Redis Set {@code gateway:ip:blacklist}）：直接返回 HTTP 403 拦截，不消耗下游资源</li>
 * </ol>
 * 容错策略：Redis 超时（500ms）或故障时自动 fail-open 回退到静态配置名单，绝不拖垮网关主链路。
 */
@Slf4j
@Component
public class IpAccessControlGlobalFilter implements GlobalFilter, Ordered {

    public static final String REDIS_WHITELIST_KEY = "gateway:ip:whitelist";
    public static final String REDIS_BLACKLIST_KEY = "gateway:ip:blacklist";
    public static final String HEADER_WHITELISTED = "X-Gateway-Whitelisted";
    public static final String HEADER_CLIENT_IP = "X-Client-Real-Ip";

    private static final Duration REDIS_TIMEOUT = Duration.ofMillis(500);

    private final ReactiveStringRedisTemplate redisTemplate;
    private final Set<String> staticWhitelist = ConcurrentHashMap.newKeySet();
    private final Set<String> staticBlacklist = ConcurrentHashMap.newKeySet();

    public IpAccessControlGlobalFilter(
            ReactiveStringRedisTemplate redisTemplate,
            @Value("${gateway.access.whitelist:}") Set<String> whitelist,
            @Value("${gateway.access.blacklist:}") Set<String> blacklist) {
        this.redisTemplate = redisTemplate;
        if (whitelist != null) {
            whitelist.stream().map(String::trim).filter(s -> !s.isEmpty()).forEach(staticWhitelist::add);
        }
        if (blacklist != null) {
            blacklist.stream().map(String::trim).filter(s -> !s.isEmpty()).forEach(staticBlacklist::add);
        }
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String clientIp = extractClientIp(request);

        // 先剥离外部伪造的白名单与真实 IP 内部头
        ServerHttpRequest.Builder cleaned = request.mutate()
                .headers(h -> {
                    h.remove(HEADER_WHITELISTED);
                    h.remove(HEADER_CLIENT_IP);
                })
                .header(HEADER_CLIENT_IP, clientIp);

        // 1. 静态白名单命中 -> 直接放行
        if (staticWhitelist.contains(clientIp)) {
            ServerHttpRequest passed = cleaned.header(HEADER_WHITELISTED, "true").build();
            return chain.filter(exchange.mutate().request(passed).build());
        }

        // 2. 静态黑名单命中 -> 直接 403 拦截
        if (staticBlacklist.contains(clientIp)) {
            log.warn("网关拦截静态黑名单 IP: ip={}, path={}", clientIp, request.getURI().getPath());
            return forbidden(exchange);
        }

        // 3. Redis 动态白名单 -> 黑名单校验（超时/故障时降级放行）
        if (redisTemplate == null) {
            return chain.filter(exchange.mutate().request(cleaned.build()).build());
        }

        return isMemberSafe(REDIS_WHITELIST_KEY, clientIp)
                .flatMap(whitelisted -> {
                    if (Boolean.TRUE.equals(whitelisted)) {
                        ServerHttpRequest passed = cleaned.header(HEADER_WHITELISTED, "true").build();
                        return chain.filter(exchange.mutate().request(passed).build());
                    }
                    return isMemberSafe(REDIS_BLACKLIST_KEY, clientIp)
                            .flatMap(blacklisted -> {
                                if (Boolean.TRUE.equals(blacklisted)) {
                                    log.warn("网关拦截 Redis 动态黑名单 IP: ip={}, path={}",
                                            clientIp, request.getURI().getPath());
                                    return forbidden(exchange);
                                }
                                return chain.filter(exchange.mutate().request(cleaned.build()).build());
                            });
                });
    }

    /**
     * 提取客户端真实 IP：优先 X-Forwarded-For 首段 -> X-Real-IP -> RemoteAddress
     */
    public String extractClientIp(ServerHttpRequest request) {
        String xff = request.getHeaders().getFirst("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String first = xff.split(",")[0].trim();
            if (!first.isEmpty() && !"unknown".equalsIgnoreCase(first)) {
                return first;
            }
        }
        String realIp = request.getHeaders().getFirst("X-Real-IP");
        if (realIp != null && !realIp.isBlank() && !"unknown".equalsIgnoreCase(realIp)) {
            return realIp.trim();
        }
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote != null && remote.getAddress() != null) {
            return remote.getAddress().getHostAddress();
        }
        return "unknown";
    }

    public Set<String> getStaticWhitelist() {
        return Collections.unmodifiableSet(staticWhitelist);
    }

    public Set<String> getStaticBlacklist() {
        return Collections.unmodifiableSet(staticBlacklist);
    }

    private Mono<Boolean> isMemberSafe(String key, String ip) {
        return redisTemplate.opsForSet().isMember(key, ip)
                .timeout(REDIS_TIMEOUT)
                .onErrorResume(ex -> {
                    log.debug("Redis 名单查询降级放行: key={}, ip={}, err={}", key, ip, ex.getMessage());
                    return Mono.just(false);
                });
    }

    private Mono<Void> forbidden(ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.FORBIDDEN);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"code\":40301,\"data\":null,\"message\":\"访问受限，您的 IP 已被拦截\"}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        // 最先执行：先拦截恶意 IP，再进入 JWT 鉴权(-100)与业务限流
        return -200;
    }
}
