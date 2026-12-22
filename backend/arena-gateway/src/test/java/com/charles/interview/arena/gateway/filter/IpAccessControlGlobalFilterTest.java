package com.charles.interview.arena.gateway.filter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.ReactiveSetOperations;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

class IpAccessControlGlobalFilterTest {

    @Test
    void staticWhitelistBypassesAndInjectsTrustedHeader() {
        IpAccessControlGlobalFilter filter = new IpAccessControlGlobalFilter(null, Set.of("10.0.0.1"), Set.of("10.0.0.1"));
        MockServerHttpRequest req = MockServerHttpRequest.get("/api/question/list")
                .header("X-Forwarded-For", "10.0.0.1, 172.16.0.1")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(req);
        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            captured.set(ex);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        assertNotNull(captured.get());
        assertEquals("true", captured.get().getRequest().getHeaders().getFirst(IpAccessControlGlobalFilter.HEADER_WHITELISTED));
        assertEquals("10.0.0.1", captured.get().getRequest().getHeaders().getFirst(IpAccessControlGlobalFilter.HEADER_CLIENT_IP));
    }

    @Test
    void staticBlacklistReturns403() {
        IpAccessControlGlobalFilter filter = new IpAccessControlGlobalFilter(null, Set.of(), Set.of("203.0.113.9"));
        MockServerHttpRequest req = MockServerHttpRequest.get("/api/interview/start")
                .header("X-Real-IP", "203.0.113.9")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(req);
        GatewayFilterChain chain = mock(GatewayFilterChain.class);

        filter.filter(exchange, chain).block();

        assertEquals(HttpStatus.FORBIDDEN, exchange.getResponse().getStatusCode());
        verifyNoInteractions(chain);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisDynamicBlacklistReturns403AndRedisErrorFailsOpen() {
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        ReactiveSetOperations<String, String> setOps = mock(ReactiveSetOperations.class);
        when(redis.opsForSet()).thenReturn(setOps);
        when(setOps.isMember(IpAccessControlGlobalFilter.REDIS_WHITELIST_KEY, "198.51.100.2")).thenReturn(Mono.just(false));
        when(setOps.isMember(IpAccessControlGlobalFilter.REDIS_BLACKLIST_KEY, "198.51.100.2")).thenReturn(Mono.just(true));

        IpAccessControlGlobalFilter filter = new IpAccessControlGlobalFilter(redis, Set.of(), Set.of());
        MockServerWebExchange blockedEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/user/login").header("X-Forwarded-For", "198.51.100.2").build());
        filter.filter(blockedEx, ex -> Mono.empty()).block();
        assertEquals(HttpStatus.FORBIDDEN, blockedEx.getResponse().getStatusCode());

        // Redis 异常时 fail-open 放行并剥离伪造头
        when(setOps.isMember(IpAccessControlGlobalFilter.REDIS_WHITELIST_KEY, "198.51.100.3"))
                .thenReturn(Mono.error(new RuntimeException("redis down")));
        when(setOps.isMember(IpAccessControlGlobalFilter.REDIS_BLACKLIST_KEY, "198.51.100.3"))
                .thenReturn(Mono.error(new RuntimeException("redis down")));

        MockServerWebExchange normalEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/health")
                        .header("X-Forwarded-For", "198.51.100.3")
                        .header(IpAccessControlGlobalFilter.HEADER_WHITELISTED, "true")
                        .build());
        AtomicReference<ServerWebExchange> passed = new AtomicReference<>();
        filter.filter(normalEx, ex -> {
            passed.set(ex);
            return Mono.empty();
        }).block();

        assertNotNull(passed.get());
        assertNull(passed.get().getRequest().getHeaders().getFirst(IpAccessControlGlobalFilter.HEADER_WHITELISTED));
    }
}
