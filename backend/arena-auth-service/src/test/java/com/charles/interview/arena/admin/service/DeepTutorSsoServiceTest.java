package com.charles.interview.arena.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import com.charles.interview.arena.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * DeepTutorSsoService 单元测试：使用内嵌 HttpServer 模拟 HKUDS/DeepTutor /api/auth/* 行为
 */
class DeepTutorSsoServiceTest {

    private HttpServer mockDeepTutor;
    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, String> users = new ConcurrentHashMap<>();
    private final AtomicBoolean mustChangePassword = new AtomicBoolean(false);
    private DeepTutorSsoService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        users.clear();
        users.put("arena_admin", "Admin@2026");
        mustChangePassword.set(false);

        mockDeepTutor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockDeepTutor.createContext("/api/auth/login", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode json = objectMapper.readTree(body);
            String u = json.path("username").asText();
            String p = json.path("password").asText();
            if (p.equals(users.get(u))) {
                exchange.getResponseHeaders().add("Set-Cookie", "dt_token=jwt-" + u + "; HttpOnly; Path=/; SameSite=Lax");
                respond(exchange, 200, "{\"ok\":true,\"username\":\"" + u + "\"}");
            } else {
                respond(exchange, 401, "{\"detail\":\"Invalid credentials\"}");
            }
        });

        mockDeepTutor.createContext("/api/auth/users", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!"Bearer jwt-arena_admin".equals(auth)) {
                respond(exchange, 403, "{\"detail\":\"Admin required\"}");
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode json = objectMapper.readTree(body);
            String u = json.path("username").asText();
            String p = json.path("password").asText();
            if (users.containsKey(u)) {
                respond(exchange, 409, "{\"detail\":\"Username already taken\"}");
                return;
            }
            users.put(u, p);
            mustChangePassword.set(true);
            respond(exchange, 201, "{\"ok\":true,\"username\":\"" + u + "\"}");
        });

        mockDeepTutor.createContext("/api/auth/profile/password", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth == null || !auth.startsWith("Bearer jwt-")) {
                respond(exchange, 401, "{\"detail\":\"Unauthorized\"}");
                return;
            }
            String u = auth.substring("Bearer jwt-".length());
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode json = objectMapper.readTree(body);
            if (!json.path("current_password").asText().equals(users.get(u))) {
                respond(exchange, 400, "{\"detail\":\"Wrong current password\"}");
                return;
            }
            users.put(u, json.path("new_password").asText());
            mustChangePassword.set(false);
            respond(exchange, 200, "{\"ok\":true}");
        });

        mockDeepTutor.start();
        String baseUrl = "http://127.0.0.1:" + mockDeepTutor.getAddress().getPort();

        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        service = new DeepTutorSsoService(
                redisTemplate,
                objectMapper,
                HttpClient.newHttpClient(),
                baseUrl,
                "arena_admin",
                "Admin@2026",
                "unit-test-sso-secret",
                60L);
    }

    @AfterEach
    void tearDown() {
        if (mockDeepTutor != null) {
            mockDeepTutor.stop(0);
        }
    }

    @Test
    void jitProvisioningCreatesIsolatedUserClearsMustChangePasswordAndIssuesTicket() {
        when(valueOps.get("access:42")).thenReturn("arena-access-42");

        DeepTutorSsoVO vo = service.issueSsoTicket(42L, "arena-access-42");

        assertNotNull(vo.getTicket());
        assertEquals("arena_u_42", vo.getUsername());
        assertEquals(60L, vo.getExpiresInSeconds());
        assertFalse(mustChangePassword.get(), "JIT 预置后必须自动清除 must_change_password");
        assertEquals(service.derivePassword("pwd:42"), users.get("arena_u_42"));
        verify(valueOps).set(eq("dt:sso:ticket:" + vo.getTicket()), contains("\"dtToken\":\"jwt-arena_u_42\""), eq(60L), eq(TimeUnit.SECONDS));
    }

    @Test
    void returningUserUsesFastPathWithoutAdminCall() {
        users.put("arena_u_7", service.derivePassword("pwd:7"));
        when(valueOps.get("access:7")).thenReturn("arena-access-7");

        DeepTutorSsoVO vo = service.issueSsoTicket(7L, "arena-access-7");

        assertEquals("arena_u_7", vo.getUsername());
        verify(valueOps).set(eq("dt:sso:ticket:" + vo.getTicket()), contains("\"dtToken\":\"jwt-arena_u_7\""), eq(60L), eq(TimeUnit.SECONDS));
    }

    @Test
    void revokedAccessTokenIsRejectedBeforeCallingDeepTutor() {
        when(valueOps.get("access:99")).thenReturn("other-token");

        assertThrows(BusinessException.class, () -> service.issueSsoTicket(99L, "stale-token"));
        assertFalse(users.containsKey("arena_u_99"));
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, int code, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
