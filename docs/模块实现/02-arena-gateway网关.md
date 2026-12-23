# 02 - arena-gateway 业务网关

> 统一入口：Nacos 动态路由 + JWT 统一鉴权 + Sentinel 分级限流 + TraceId 注入 + SSE 透传。
> 端口 8080，WebFlux 技术栈，不依赖 arena-common。

---

## 职责定位

- 所有 `/api/**` 流量的唯一入口（Nginx 80 → arena-gateway:8080 → 各微服务）。
- **认证前置**：解析 JWT + 查 Redis 白名单，通过后注入可信内部头 `X-User-Id` / `X-Trace-Id`；下游 Java 服务保留 JwtInterceptor 二次校验（MVP 双保险），Python 服务直接信任 `X-User-Id`。
- **限流前置**：按路由维度分级限流，LLM 类接口严格、题库查询放宽。
- **路由**：按服务名走 Nacos 负载均衡（`lb://`），Java 与 Python 服务一视同仁。

## 关键文件

- `backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/GatewayApplication.java`
- `backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/filter/IpAccessControlGlobalFilter.java`（Order=-200，静态+Redis 动态 IP 黑白名单，500ms fail-open）
- `backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/filter/DeepTutorSsoGatewayFilter.java`（Order=-110，HKUDS/DeepTutor 一次性 SSO 票据消费、HttpOnly Cookie 种植与 Redis 统一登出吊销）
- `backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/filter/JwtAuthGlobalFilter.java`（Order=-100，JWT+Redis 鉴权 + TraceId）
- `backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/filter/ClientTypeGlobalFilter.java`（Order=-90，`X-Client-Type` 多端适配与分页/精简头注入）
- `backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/config/SentinelGatewayConfig.java`（路由级 QPS + 单 IP 热点防刷 + 异常/慢调用熔断降级）
- `backend/arena-gateway/src/main/resources/application.yaml`
- `backend/arena-gateway/pom.xml`

## 实现要点

### 1. 过滤器链与执行顺序

`JwtAuthGlobalFilter implements GlobalFilter, Ordered`，`getOrder()` 返回 **-100**，保证在路由转发（NettyRoutingFilter）和大部分内置过滤器之前执行。链上还有 `SentinelGatewayFilter`（限流）与 `CorsWebFilter`（跨域）。

### 2. JWT 校验口径（与 auth 服务签发一致）

密钥与 arena-common `JwtUtil` 完全一致（HMAC-SHA，`Keys.hmacShaKeyFor`），只认 `type=access` 的 token，Redis key 为 `access:{userId}`，用 **ReactiveStringRedisTemplate**（响应式，不阻塞 Netty 事件循环）：

```java
String userId = claims.getSubject();
return redisTemplate.opsForValue().get("access:" + userId)
        .defaultIfEmpty("")
        .flatMap(stored -> {
            if (!token.equals(stored)) {
                return unauthorized(exchange, "token 已失效，请重新登录");
            }
            ServerHttpRequest authed = mutated.header("X-User-Id", userId).build();
            return chain.filter(exchange.mutate().request(authed).build());
        });
```

三重校验：签名有效 + 未过期（Jwts.parser 抛异常即拒）+ Redis 白名单值逐字节相等（登出/换设备后旧 token 立即失效）。失败统一返回 401，body 为 `{"code":40100,"data":null,"message":"..."}`。

### 3. 头剥离与 TraceId（防伪造是关键细节）

外部请求可能自带 `X-User-Id` 冒充他人。过滤器**先 remove 再注入**：

```java
ServerHttpRequest.Builder mutated = request.mutate()
        .headers(h -> {
            h.remove("X-User-Id");
            h.remove("X-User-Roles");
        })
        .header("X-Trace-Id", finalTraceId);
```

TraceId 有则透传、无则生成 32 位 UUID，全链路（Java log / Python Loguru / Kafka 事件信封）共用。

### 4. 白名单 + 可选登录态

WHITE_LIST（startsWith 匹配）：`/api/user/register|login|refresh`、`/api/health`、`/swagger-ui`、`/v3/api-docs`、题目/题库公开浏览四个接口、`/api/rag/suggest`。白名单接口**带有效 token 也注入 userId**（个性化字段如复习次数/已掌握需要登录态），无效 token 静默忽略不报错。

### 5. Sentinel 网关限流（按路由分级）

`SentinelGatewayConfig` 用 `@PostConstruct` 内置规则（MVP，后续可迁 Nacos 动态数据源）：

| 路由 ID | QPS 阈值 | 理由 |
|---|---|---|
| arena-interview-route | 5（单 IP 2） | LLM 成本高 |
| arena-deeptutor-route | 60（单 IP 30） | 官方 HKUDS/DeepTutor Web + API 统一入口 |
| arena-deeptutor-ws-route | 20（单 IP 10） | DeepTutor WebSocket 实时通道 |
| arena-job-route | 5 | JD 抽取/匹配调 LLM |
| arena-auth-route | 10（单 IP 5） | 登录与 DeepTutor SSO 换票防撞库 |
| arena-question-route | 50 | 读多写少，放宽 |

```java
rules.add(new GatewayFlowRule("arena-interview-route")
        .setCount(5).setIntervalSec(1));
...
GatewayRuleManager.loadRules(rules);
```

被限流时 `GatewayCallbackManager.setBlockHandler` 返回 429 + `{"code":40300,...,"message":"请求过于频繁，请稍后重试"}`。配套 Bean：`SentinelGatewayFilter` + `SentinelGatewayBlockExceptionHandler`（缺后者会抛裸异常）。CORS 用 `CorsWebFilter`：allowedOriginPattern("*") + allowCredentials(true)。

### 6. 路由表（Nacos lb://）

| 路由 ID | Path 断言 | 目标服务 |
|---|---|---|
| arena-auth-route | /api/user/** | lb://arena-auth-service |
| arena-question-route | /api/question/**, /api/questionBank/**, /api/testCase/**, /api/judge/**, /api/memory/**, /api/rag/**, /api/health | lb://arena-question-service |
| arena-interview-route | /api/interview/** | lb://arena-interview-service |
| arena-job-route | /api/job/** | lb://arena-job-service（Python） |
| arena-deeptutor-ws-route | Header: X-Gateway-Channel=deeptutor & Upgrade=websocket | ws://hkuds-deeptutor:3782 |
| arena-deeptutor-route | Header: X-Gateway-Channel=deeptutor | http://hkuds-deeptutor:3782 |

Python 服务通过 nacos-sdk-python 以同名注册，网关无需感知语言差异。

### 7. SSE / LLM 长请求透传

`spring.cloud.gateway.httpclient.response-timeout: 120s`（connect-timeout 5000ms）：面试回答/学习路径生成一次 LLM 调用可能超过默认超时。Gateway 基于 Reactor Netty 天然流式转发，不缓冲 SSE；再往外一层 Nginx 对 `/api/rag/chat/stream` 单独 `proxy_buffering off` + 3600s 读超时（见文档 10）。

## 配置说明

- `server.port: 8080`；Redis 连 `${REDIS_HOST}` db0（与 auth 写白名单同一个库，这是口径一致的前提）。
- `spring.cloud.nacos.discovery.server-addr: ${NACOS_ADDR:117.72.62.12:8848}`。
- actuator 暴露 `health,info,gateway`（gateway 端点可查路由表，排障用）。
- pom 关键依赖：`spring-cloud-starter-gateway-server-webflux`、`spring-cloud-starter-alibaba-nacos-discovery`、`spring-cloud-starter-loadbalancer`、`sentinel-spring-cloud-gateway-adapter:1.8.8`、`spring-boot-starter-data-redis-reactive`、jjwt 0.12.6 三件套。
- 容器内存 500m，JVM `-Xms256m -Xmx400m -XX:MaxMetaspaceSize=160m`。

### 8. token 提取与解析（兼容 Bearer）

```java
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
        return null;   // 签名错/过期统一视为无效
    }
}
```

### 9. 一次请求的完整时序

```
客户端 → Nginx:80
  → JwtAuthGlobalFilter(order=-100)
      1. 取/生成 X-Trace-Id
      2. remove X-User-Id / X-User-Roles（防伪造）
      3. 白名单？→ 可选登录态注入 → 放行
      4. 非白名单：extractToken → parse → type=access
         → Redis GET access:{userId} → 逐字节比对
      5. 注入 X-User-Id
  → SentinelGatewayFilter（按路由 QPS 判定，超限 429/40300）
  → RouteToRequestUrlFilter（lb:// 经 LoadBalancer 选 Nacos 实例）
  → NettyRoutingFilter 转发（response-timeout 120s）
  → 下游服务 JwtInterceptor 二次校验（Java）/ 直接信任头（Python）
```

## 面试怎么讲

**Q1：网关鉴权和下游拦截器不重复吗？为什么保留两层？**
答：职责不同。网关做「统一入口鉴权 + 注入可信身份头」，让 Python 服务不用实现 JWT；下游 Java 的 JwtInterceptor 是 MVP 双保险，防止有人绕过网关直连服务端口（生产可用网络策略只放行网关）。长期演进方向是下游只信任内部头 + 网络隔离，去掉二次解析。这体现「认证在边缘、授权在服务」的分层思路。

**Q2：为什么必须先 remove X-User-Id 再注入？**
答：内部头是下游的信任凭据，如果不清除外部同名头，攻击者带 `X-User-Id: 1` 访问白名单接口就能冒充用户 1。这是网关改造最常见的越权漏洞。我们的实现里白名单路径也走 mutate 后的 request，保证任何路径都不会透传伪造头。

**Q3：限流为什么按路由分级而不是全局一个阈值？**
答：成本模型不同。面试一次请求触发多步 Agent + LLM 调用（5 QPS），DeepTutor 完整前端工作区并发拉取静态资源与 API（60 QPS + WS 20 QPS），题库查询读多写少（50 QPS），对系统压力差一个数量级。Sentinel 的 GatewayFlowRule 天然支持 route + 单 IP 热点维度，被限流返回 429 + 统一 JSON，熔断返回 503。

## 复习检查清单

- [ ] 能画出请求链：Nginx → Gateway(JWT→Sentinel→路由) → 服务(JwtInterceptor)
- [ ] 记住 getOrder()=-100 的含义与 JWT 三重校验（签名/type=access/Redis 相等）
- [ ] 能背出五条路由的 Path 前缀与 QPS 阈值（5/3/5/10/50）
- [ ] 能解释白名单「可选登录态」的业务动机（公开题目页的个性化字段）
- [ ] 知道 response-timeout 120s 与 Nginx SSE 配置的配合关系
- [ ] 能说出 40100 / 40300 两个错误码分别对应鉴权失败与限流
