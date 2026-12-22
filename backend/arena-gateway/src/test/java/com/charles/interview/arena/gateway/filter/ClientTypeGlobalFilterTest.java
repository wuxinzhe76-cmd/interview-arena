package com.charles.interview.arena.gateway.filter;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

class ClientTypeGlobalFilterTest {

    private final ClientTypeGlobalFilter filter = new ClientTypeGlobalFilter();

    @Test
    void normalizesMobileClientAndSetsCompactHeaders() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/question/list/page/vo")
                        .header("X-Client-Type", "miniprogram")
                        .header("X-Client-Page-Size", "999")
                        .build());
        AtomicReference<ServerWebExchange> passed = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            passed.set(ex);
            return Mono.empty();
        }).block();

        assertEquals("wechat_mp", passed.get().getRequest().getHeaders().getFirst(ClientTypeGlobalFilter.HEADER_CLIENT_TYPE));
        assertEquals("10", passed.get().getRequest().getHeaders().getFirst(ClientTypeGlobalFilter.HEADER_PAGE_SIZE));
        assertEquals("true", passed.get().getRequest().getHeaders().getFirst(ClientTypeGlobalFilter.HEADER_COMPACT));
        assertEquals("wechat_mp", exchange.getResponse().getHeaders().getFirst(ClientTypeGlobalFilter.HEADER_CLIENT_TYPE));
    }

    @Test
    void defaultsUnknownClientToWeb() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/health").build());
        AtomicReference<ServerWebExchange> passed = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            passed.set(ex);
            return Mono.empty();
        }).block();

        assertEquals("web", passed.get().getRequest().getHeaders().getFirst(ClientTypeGlobalFilter.HEADER_CLIENT_TYPE));
        assertEquals("20", passed.get().getRequest().getHeaders().getFirst(ClientTypeGlobalFilter.HEADER_PAGE_SIZE));
        assertEquals("false", passed.get().getRequest().getHeaders().getFirst(ClientTypeGlobalFilter.HEADER_COMPACT));
    }
}
