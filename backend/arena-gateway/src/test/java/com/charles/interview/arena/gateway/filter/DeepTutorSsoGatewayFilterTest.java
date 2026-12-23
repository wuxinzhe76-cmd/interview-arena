package com.charles.interview.arena.gateway.filter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

import com.fasterxml.jackson.databind.ObjectMapper;

import reactor.core.publisher.Mono;

/**
 * DeepTutorSsoGatewayFilter 单元测试：验证 SSO 回调换 Cookie、统一会话校验与登出秒级吊销
 */
class DeepTutorSsoGatewayFilterTest {

    private ReactiveStringRedisTemplate redisTemplate;
    private ReactiveValueOperations<String, String> valueOps;
    private DeepTutorSsoGatewayFilter filter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(ReactiveStringRedisTemplate.class);
        valueOps = mock(ReactiveValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        filter = new DeepTutorSsoGatewayFilter(redisTemplate, new ObjectMapper());
    }

    @Test
    void nonDeepTutorChannelPassesThroughUntouched() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/question/list").build());
        AtomicReference<Boolean> called = new AtomicReference<>(false);
        GatewayFilterChain chain = ex -> {
            called.set(true);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        assertTrue(called.get());
        assertNull(exchange.getAttribute(DeepTutorSsoGatewayFilter.ATTR_DEEPTUTOR_AUTHED));
    }

    @Test
    void ssoCallbackConsumesTicketSetsHttpOnlyCookiesAndRedirects() {
        String ticketPayload = "{\"userId\":15,\"accessToken\":\"at-15\",\"dtToken\":\"dt-jwt-15\"}";
        when(valueOps.getAndDelete("dt:sso:ticket:tkt123")).thenReturn(Mono.just(ticketPayload));
        when(valueOps.get("access:15")).thenReturn(Mono.just("at-15"));

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/dt-sso/callback?ticket=tkt123")
                        .header(DeepTutorSsoGatewayFilter.HEADER_GATEWAY_CHANNEL, "deeptutor")
                        .build());

        filter.filter(exchange, ex -> Mono.empty()).block();

        assertEquals(HttpStatus.FOUND, exchange.getResponse().getStatusCode());
        assertEquals("/", exchange.getResponse().getHeaders().getFirst(HttpHeaders.LOCATION));
        assertEquals("dt-jwt-15", exchange.getResponse().getCookies().getFirst("dt_token").getValue());
        assertTrue(exchange.getResponse().getCookies().getFirst("dt_token").isHttpOnly());
        assertEquals("15", exchange.getResponse().getCookies().getFirst("arena_dt_uid").getValue());
        assertEquals("at-15", exchange.getResponse().getCookies().getFirst("arena_dt_at").getValue());
    }

    @Test
    void validSessionInjectsTrustedUserIdAndForwards() {
        when(valueOps.get("access:15")).thenReturn(Mono.just("at-15"));

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/knowledge-bases/list")
                        .header(DeepTutorSsoGatewayFilter.HEADER_GATEWAY_CHANNEL, "deeptutor")
                        .header("X-User-Id", "999999")
                        .cookie(new HttpCookie("dt_token", "dt-jwt-15"))
                        .cookie(new HttpCookie("arena_dt_uid", "15"))
                        .cookie(new HttpCookie("arena_dt_at", "at-15"))
                        .build());

        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        filter.filter(exchange, ex -> {
            forwarded.set(ex);
            return Mono.empty();
        }).block();

        assertNotNull(forwarded.get());
        assertEquals("15", forwarded.get().getRequest().getHeaders().getFirst("X-User-Id"));
        assertEquals(Boolean.TRUE, forwarded.get().getAttribute(DeepTutorSsoGatewayFilter.ATTR_DEEPTUTOR_AUTHED));
    }

    @Test
    void logoutInInterviewArenaImmediatelyRevokesDeepTutorAccess() {
        // 模拟用户已在 Interview Arena 登出：Redis access:15 已删除
        when(valueOps.get("access:15")).thenReturn(Mono.empty());

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/chat/send")
                        .header(DeepTutorSsoGatewayFilter.HEADER_GATEWAY_CHANNEL, "deeptutor")
                        .cookie(new HttpCookie("dt_token", "dt-jwt-15"))
                        .cookie(new HttpCookie("arena_dt_uid", "15"))
                        .cookie(new HttpCookie("arena_dt_at", "at-15"))
                        .build());

        AtomicReference<Boolean> forwarded = new AtomicReference<>(false);
        filter.filter(exchange, ex -> {
            forwarded.set(true);
            return Mono.empty();
        }).block();

        assertFalse(forwarded.get());
        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        assertEquals(0L, exchange.getResponse().getCookies().getFirst("dt_token").getMaxAge().getSeconds());
    }

    @Test
    void staticNextAssetPassesWithoutCookie() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/_next/static/chunks/app.js")
                        .header(DeepTutorSsoGatewayFilter.HEADER_GATEWAY_CHANNEL, "deeptutor")
                        .build());

        AtomicReference<Boolean> forwarded = new AtomicReference<>(false);
        filter.filter(exchange, ex -> {
            forwarded.set(true);
            return Mono.empty();
        }).block();

        assertTrue(forwarded.get());
    }
}
