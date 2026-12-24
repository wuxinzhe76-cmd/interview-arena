package com.charles.interview.arena.admin.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.charles.interview.arena.common.ErrorCode;
import com.charles.interview.arena.exception.BusinessException;
import com.charles.interview.arena.exception.ThrowUtils;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

/**
 * HKUDS/DeepTutor 统一身份 Token Exchange + JIT 账号预置服务
 * <p>
 * 流程：
 * <ol>
 *   <li>根据 Interview Arena 的 {@code userId} 派生隔离的 DeepTutor 账号 {@code arena_u_{userId}} 与 HMAC 密码</li>
 *   <li>Fast Path：直接调用 DeepTutor {@code POST /api/auth/login} 拿该用户专属的 {@code dt_token}</li>
 *   <li>JIT Provisioning Path（首次进入或密码需同步）：用引导管理员登录 → {@code POST /api/auth/users} 创建用户 →
 *       调用 {@code PUT /api/auth/profile/password} 清除 {@code must_change_password} 标志 → 再次登录拿 {@code dt_token}</li>
 *   <li>生成 60s 一次性随机 ticket 写入 Redis {@code dt:sso:ticket:{ticket}}，与 {@code access:{userId}} 绑定，
 *       供 {@code arena-gateway} 的 {@code /dt-sso/callback} 原子消费并种植 HttpOnly Cookie</li>
 * </ol>
 */
@Slf4j
@Service
public class DeepTutorSsoService {

    public static final String SSO_TICKET_PREFIX = "dt:sso:ticket:";
    private static final String ACCESS_TOKEN_PREFIX = "access:";
    private static final String DT_COOKIE_NAME = "dt_token";

    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String deepTutorBaseUrl;
    private final String adminUsername;
    private final String adminPassword;
    private final String ssoSecret;
    private final long ticketTtlSeconds;

    @Autowired
    public DeepTutorSsoService(
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            @Value("${deeptutor.internal-url:http://hkuds-deeptutor:8001}") String deepTutorBaseUrl,
            @Value("${deeptutor.admin-username:arena_admin}") String adminUsername,
            @Value("${deeptutor.admin-password:ArenaTutor@2026!}") String adminPassword,
            @Value("${deeptutor.sso-secret:interview-arena-deeptutor-sso-secret-2026}") String ssoSecret,
            @Value("${deeptutor.ticket-ttl-seconds:60}") long ticketTtlSeconds) {
        this(stringRedisTemplate, objectMapper,
                // DeepTutor 后端 uvicorn/h11 不支持 h2c 升级，必须显式固定 HTTP/1.1
                HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofSeconds(5))
                        .build(),
                deepTutorBaseUrl, adminUsername, adminPassword, ssoSecret, ticketTtlSeconds);
    }

    DeepTutorSsoService(
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            HttpClient httpClient,
            String deepTutorBaseUrl,
            String adminUsername,
            String adminPassword,
            String ssoSecret,
            long ticketTtlSeconds) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.deepTutorBaseUrl = deepTutorBaseUrl.endsWith("/")
                ? deepTutorBaseUrl.substring(0, deepTutorBaseUrl.length() - 1)
                : deepTutorBaseUrl;
        this.adminUsername = adminUsername;
        this.adminPassword = adminPassword;
        this.ssoSecret = ssoSecret;
        this.ticketTtlSeconds = ticketTtlSeconds;
    }

    /**
     * 为当前已登录用户签发一次性 DeepTutor SSO 票据
     */
    public DeepTutorSsoVO issueSsoTicket(Long userId, String accessToken) {
        ThrowUtils.throwIf(userId == null || userId <= 0, ErrorCode.NOT_LOGIN_ERROR, "未登录");
        ThrowUtils.throwIf(accessToken == null || accessToken.isBlank(), ErrorCode.NOT_LOGIN_ERROR, "缺少有效登录令牌");

        // 二次确认当前 accessToken 仍在 Redis 白名单中，防止已登出令牌换票
        String storedToken = stringRedisTemplate.opsForValue().get(ACCESS_TOKEN_PREFIX + userId);
        ThrowUtils.throwIf(!accessToken.equals(storedToken), ErrorCode.NOT_LOGIN_ERROR, "登录态已失效，请重新登录");

        String dtUsername = buildDeepTutorUsername(userId);
        String finalPassword = derivePassword("pwd:" + userId);
        String tempPassword = derivePassword("init:" + userId);

        String dtToken = loginAndExtractCookie(dtUsername, finalPassword);
        if (dtToken == null) {
            dtToken = provisionAndLogin(dtUsername, tempPassword, finalPassword);
        }

        String ticket = UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> payload = new HashMap<>();
        payload.put("userId", userId);
        payload.put("accessToken", accessToken);
        payload.put("dtToken", dtToken);
        payload.put("dtUsername", dtUsername);

        try {
            String json = objectMapper.writeValueAsString(payload);
            stringRedisTemplate.opsForValue().set(
                    SSO_TICKET_PREFIX + ticket, json, ticketTtlSeconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.error("写入 DeepTutor SSO 票据到 Redis 失败: userId={}", userId, e);
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "签发 DeepTutor 会话票据失败");
        }

        return DeepTutorSsoVO.builder()
                .ticket(ticket)
                .username(dtUsername)
                .expiresInSeconds(ticketTtlSeconds)
                .build();
    }

    public String buildDeepTutorUsername(Long userId) {
        return "arena_u_" + userId;
    }

    public String derivePassword(String seed) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(ssoSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(seed.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 10; i++) {
                hex.append(String.format("%02x", raw[i]));
            }
            return "Dt@" + hex + "9!";
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "派生 DeepTutor 凭据失败");
        }
    }

    private String provisionAndLogin(String dtUsername, String tempPassword, String finalPassword) {
        String adminToken = loginAndExtractCookie(adminUsername, adminPassword);
        if (adminToken == null) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "DeepTutor 管理员认证失败，请检查容器状态与引导配置");
        }

        // 1. 尝试创建隔离用户（已存在返回 409）
        HttpResponse<String> createResp = sendJson(
                "POST", "/api/auth/users", adminToken,
                Map.of("username", dtUsername, "password", tempPassword, "preset", "standard"));

        if (createResp.statusCode() == 409) {
            // 用户已存在但 finalPassword 登录失败（例如曾被重置或首次改密中断）-> 管理员重置为 tempPassword
            HttpResponse<String> resetResp = sendJson(
                    "PUT", "/api/auth/users/" + dtUsername + "/password", adminToken,
                    Map.of("new_password", tempPassword));
            if (resetResp.statusCode() < 200 || resetResp.statusCode() >= 300) {
                log.error("DeepTutor 重置用户密码失败: username={}, status={}, body={}",
                        dtUsername, resetResp.statusCode(), resetResp.body());
                throw new BusinessException(ErrorCode.SYSTEM_ERROR, "同步 DeepTutor 用户凭据失败");
            }
        } else if (createResp.statusCode() < 200 || createResp.statusCode() >= 300) {
            log.error("DeepTutor 创建用户失败: username={}, status={}, body={}",
                    dtUsername, createResp.statusCode(), createResp.body());
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "初始化 DeepTutor 账号失败");
        }

        // 2. 用临时密码登录并通过 /profile/password 改为正式密码，自动清除 must_change_password 标志
        String tempToken = loginAndExtractCookie(dtUsername, tempPassword);
        if (tempToken == null) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "DeepTutor 新账号初始化登录失败");
        }

        HttpResponse<String> changeResp = sendJson(
                "PUT", "/api/auth/profile/password", tempToken,
                Map.of("current_password", tempPassword, "new_password", finalPassword));
        if (changeResp.statusCode() < 200 || changeResp.statusCode() >= 300) {
            log.warn("DeepTutor 清除首次改密标记失败(降级使用临时令牌): username={}, status={}",
                    dtUsername, changeResp.statusCode());
            return tempToken;
        }

        // 3. 用正式密码重新登录拿到最终 dt_token
        String finalToken = loginAndExtractCookie(dtUsername, finalPassword);
        if (finalToken == null) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "DeepTutor 账号切换登录后签发令牌失败");
        }
        return finalToken;
    }

    private String loginAndExtractCookie(String username, String password) {
        HttpResponse<String> resp = sendJson(
                "POST", "/api/auth/login", null,
                Map.of("username", username, "password", password));
        if (resp.statusCode() == 401 || resp.statusCode() == 403) {
            return null;
        }
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            log.error("DeepTutor 登录接口异常: username={}, status={}, body={}",
                    username, resp.statusCode(), resp.body());
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "DeepTutor 认证服务异常(" + resp.statusCode() + ")");
        }
        String cookieToken = extractCookie(resp.headers().allValues("set-cookie"), DT_COOKIE_NAME);
        if (cookieToken == null || cookieToken.isBlank()) {
            log.error("DeepTutor 登录成功但未返回 {} Cookie: username={}", DT_COOKIE_NAME, username);
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "DeepTutor 未返回会话令牌");
        }
        return cookieToken;
    }

    private HttpResponse<String> sendJson(String method, String path, String bearerToken, Map<String, Object> body) {
        try {
            String json = objectMapper.writeValueAsString(body);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(deepTutorBaseUrl + path))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            if (bearerToken != null && !bearerToken.isBlank()) {
                builder.header("Authorization", "Bearer " + bearerToken);
            }
            return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("调用 DeepTutor 内部接口失败: {} {}", method, path, e);
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "DeepTutor 服务正在启动或暂不可达，请稍后重试");
        }
    }

    static String extractCookie(List<String> setCookieHeaders, String cookieName) {
        if (setCookieHeaders == null || setCookieHeaders.isEmpty()) {
            return null;
        }
        String prefix = cookieName + "=";
        for (String header : setCookieHeaders) {
            if (header == null) {
                continue;
            }
            String[] parts = header.split(";");
            for (String part : parts) {
                String trimmed = part.trim();
                if (trimmed.startsWith(prefix)) {
                    String val = trimmed.substring(prefix.length()).trim();
                    if (val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2) {
                        val = val.substring(1, val.length() - 1);
                    }
                    return val;
                }
            }
        }
        return null;
    }
}
