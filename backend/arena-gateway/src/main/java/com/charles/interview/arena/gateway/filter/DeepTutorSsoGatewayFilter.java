package com.charles.interview.arena.gateway.filter;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * HKUDS/DeepTutor 统一网关 SSO 与会话吊销过滤器（Order = -110，位于 IP 黑白名单之后、JWT 鉴权之前）
 * <p>
 * 仅作用于由 Nginx DeepTutor 入口注入 {@code X-Gateway-Channel: deeptutor} 的流量：
 * <ol>
 *   <li>{@code GET /dt-sso/callback?ticket=...}：原子消费 Redis 一次性票据 {@code dt:sso:ticket:{ticket}}，
 *       二次校验 {@code access:{userId}}，种植 HttpOnly Cookie（{@code dt_token} + {@code arena_dt_uid} + {@code arena_dt_at}），
 *       302 重定向到 DeepTutor 根路径 {@code /}</li>
 *   <li>静态资源白名单（{@code /_next/static/**}、图标、字体等）直接放行，避免 Next.js 资源与图片优化器失联</li>
 *   <li>其余所有页面 / API / WebSocket 请求实时校验 Cookie 中的 {@code arena_dt_uid} + {@code arena_dt_at}
 *       是否仍与 Redis {@code access:{userId}} 一致——用户在 Interview Arena 登出或被踢下线时，DeepTutor 权限秒级吊销</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeepTutorSsoGatewayFilter implements GlobalFilter, Ordered {

    public static final String HEADER_GATEWAY_CHANNEL = "X-Gateway-Channel";
    public static final String CHANNEL_DEEPTUTOR = "deeptutor";
    public static final String ATTR_DEEPTUTOR_AUTHED = "arena.deeptutor.authed";

    public static final String SSO_CALLBACK_PATH = "/dt-sso/callback";
    public static final String SSO_TICKET_PREFIX = "dt:sso:ticket:";
    public static final String ACCESS_TOKEN_PREFIX = "access:";

    public static final String COOKIE_DT_TOKEN = "dt_token";
    public static final String COOKIE_ARENA_UID = "arena_dt_uid";
    public static final String COOKIE_ARENA_AT = "arena_dt_at";

    private static final Duration COOKIE_MAX_AGE = Duration.ofHours(24);
    private static final Duration REDIS_TIMEOUT = Duration.ofSeconds(2);
    private static final Pattern STATIC_EXT = Pattern.compile(
            ".*\\.(?:png|jpe?g|gif|svg|ico|webp|avif|woff2?|ttf|otf|css|js|map|wasm)$",
            Pattern.CASE_INSENSITIVE);

    private final ReactiveStringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String channel = request.getHeaders().getFirst(HEADER_GATEWAY_CHANNEL);
        if (!CHANNEL_DEEPTUTOR.equalsIgnoreCase(channel)) {
            return chain.filter(exchange);
        }

        // 标记为 DeepTutor 通道，后续 JwtAuthGlobalFilter(-100) 不再重复校验 Bearer Header
        exchange.getAttributes().put(ATTR_DEEPTUTOR_AUTHED, Boolean.TRUE);
        String path = request.getURI().getPath();

        // 1. 一次性 SSO 回调换取 Cookie
        if (SSO_CALLBACK_PATH.equals(path)) {
            return handleSsoCallback(exchange);
        }

        // 2. 非敏感静态资源放行（避免 Next.js 静态块 / 图片优化器因无 Cookie 失败）
        if (isStaticExempt(path)) {
            return chain.filter(exchange);
        }

        // 3. 统一登录态校验：Cookie 中的 arena_dt_uid + arena_dt_at 必须与 Redis access:{userId} 匹配
        String userId = cookieValue(request, COOKIE_ARENA_UID);
        String accessToken = cookieValue(request, COOKIE_ARENA_AT);
        String dtToken = cookieValue(request, COOKIE_DT_TOKEN);
        if (userId == null || accessToken == null || dtToken == null) {
            return rejectUnauthorized(exchange, path, "请先登录 Interview Arena 后进入 DeepTutor 学习空间");
        }

        return redisTemplate.opsForValue().get(ACCESS_TOKEN_PREFIX + userId)
                .timeout(REDIS_TIMEOUT)
                .defaultIfEmpty("")
                .onErrorResume(ex -> {
                    log.error("校验 DeepTutor 统一会话 Redis 异常: userId={}, err={}", userId, ex.getMessage());
                    return Mono.just("");
                })
                .flatMap(stored -> {
                    if (!accessToken.equals(stored)) {
                        log.info("DeepTutor 会话已随统一网关吊销: userId={}, path={}", userId, path);
                        return rejectUnauthorized(exchange, path, "Interview Arena 登录态已过期或已登出，请重新登录");
                    }
                    String traceId = request.getHeaders().getFirst("X-Trace-Id");
                    if (traceId == null || traceId.isBlank()) {
                        traceId = UUID.randomUUID().toString().replace("-", "");
                    }
                    final String finalTraceId = traceId;
                    ServerHttpRequest authed = request.mutate()
                            .headers(h -> {
                                h.remove("X-User-Id");
                                h.remove("X-User-Roles");
                            })
                            .header("X-User-Id", userId)
                            .header("X-Trace-Id", finalTraceId)
                            .build();
                    return chain.filter(exchange.mutate().request(authed).build());
                });
    }

    private Mono<Void> handleSsoCallback(ServerWebExchange exchange) {
        String ticket = exchange.getRequest().getQueryParams().getFirst("ticket");
        if (ticket == null || ticket.isBlank()) {
            return rejectUnauthorized(exchange, SSO_CALLBACK_PATH, "缺少 DeepTutor SSO 票据");
        }

        return redisTemplate.opsForValue().getAndDelete(SSO_TICKET_PREFIX + ticket.trim())
                .timeout(REDIS_TIMEOUT)
                .defaultIfEmpty("")
                .onErrorResume(ex -> {
                    log.error("消费 DeepTutor SSO 票据失败: err={}", ex.getMessage());
                    return Mono.just("");
                })
                .flatMap(raw -> {
                    if (raw.isBlank()) {
                        return rejectUnauthorized(exchange, SSO_CALLBACK_PATH, "DeepTutor SSO 票据无效或已过期，请刷新页面重试");
                    }
                    try {
                        JsonNode node = objectMapper.readTree(raw);
                        String userId = node.path("userId").asText("");
                        String accessToken = node.path("accessToken").asText("");
                        String dtToken = node.path("dtToken").asText("");
                        if (userId.isBlank() || accessToken.isBlank() || dtToken.isBlank()) {
                            return rejectUnauthorized(exchange, SSO_CALLBACK_PATH, "DeepTutor SSO 票据载荷不完整");
                        }
                        return redisTemplate.opsForValue().get(ACCESS_TOKEN_PREFIX + userId)
                                .timeout(REDIS_TIMEOUT)
                                .defaultIfEmpty("")
                                .flatMap(stored -> {
                                    if (!accessToken.equals(stored)) {
                                        return rejectUnauthorized(exchange, SSO_CALLBACK_PATH, "Interview Arena 登录态已失效，请重新登录");
                                    }
                                    ServerHttpResponse response = exchange.getResponse();
                                    response.addCookie(buildCookie(COOKIE_DT_TOKEN, dtToken, COOKIE_MAX_AGE));
                                    response.addCookie(buildCookie(COOKIE_ARENA_UID, userId, COOKIE_MAX_AGE));
                                    response.addCookie(buildCookie(COOKIE_ARENA_AT, accessToken, COOKIE_MAX_AGE));
                                    response.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-store");
                                    response.setStatusCode(HttpStatus.FOUND);
                                    response.getHeaders().set(HttpHeaders.LOCATION, "/");
                                    return response.setComplete();
                                });
                    } catch (Exception e) {
                        log.error("解析 DeepTutor SSO 票据失败", e);
                        return rejectUnauthorized(exchange, SSO_CALLBACK_PATH, "DeepTutor SSO 票据格式错误");
                    }
                });
    }

    private Mono<Void> rejectUnauthorized(ServerWebExchange exchange, String path, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.addCookie(buildCookie(COOKIE_DT_TOKEN, "", Duration.ZERO));
        response.addCookie(buildCookie(COOKIE_ARENA_UID, "", Duration.ZERO));
        response.addCookie(buildCookie(COOKIE_ARENA_AT, "", Duration.ZERO));
        response.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setStatusCode(HttpStatus.UNAUTHORIZED);

        boolean jsonResponse = path.startsWith("/api/") || path.equals("/ws") || path.startsWith("/ws/");
        String body;
        if (jsonResponse) {
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            body = "{\"code\":40100,\"data\":null,\"message\":\"" + message + "\"}";
        } else {
            response.getHeaders().setContentType(new MediaType("text", "html", StandardCharsets.UTF_8));
            body = "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"/><title>需要统一登录</title>"
                    + "<style>body{font-family:-apple-system,BlinkMacSystemFont,sans-serif;display:flex;align-items:center;"
                    + "justify-content:center;min-height:100vh;margin:0;background:#faf8f5;color:#1f2937;}"
                    + ".card{max-width:420px;padding:28px 32px;border-radius:16px;background:#fff;border:1px solid #e5e7eb;"
                    + "box-shadow:0 8px 24px rgba(0,0,0,.06);text-align:center;}h2{margin:0 0 10px;font-size:18px;}"
                    + "p{margin:0;font-size:14px;color:#4b5563;line-height:1.6;}</style></head>"
                    + "<body><div class=\"card\"><h2>DeepTutor 访问受统一网关保护</h2><p>" + message + "</p></div></body></html>";
        }
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    private ResponseCookie buildCookie(String name, String value, Duration maxAge) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .path("/")
                .sameSite("Lax")
                .maxAge(maxAge)
                .build();
    }

    private String cookieValue(ServerHttpRequest request, String name) {
        HttpCookie cookie = request.getCookies().getFirst(name);
        if (cookie == null || cookie.getValue().isBlank()) {
            return null;
        }
        return cookie.getValue();
    }

    static boolean isStaticExempt(String path) {
        return path.startsWith("/_next/static/")
                || path.startsWith("/_next/image")
                || path.startsWith("/favicon")
                || path.startsWith("/images/")
                || path.startsWith("/icons/")
                || STATIC_EXT.matcher(path).matches();
    }

    @Override
    public int getOrder() {
        // 在 IpAccessControlGlobalFilter(-200) 之后，JwtAuthGlobalFilter(-100) 之前
        return -110;
    }
}
