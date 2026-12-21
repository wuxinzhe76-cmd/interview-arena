# 03 - arena-auth-service 认证服务

> 最轻量的 Java 服务：注册 / 登录 / 双 Token / Redis 白名单 / 登出 / 刷新。
> 端口 8081，只连 MySQL + Redis，不引入 AI/ES/Kafka。

---

## 职责定位

- 用户域唯一归属：`user` 表的读写、密码校验、token 签发与生命周期管理。
- 签发口径被三方消费：网关 `JwtAuthGlobalFilter`、下游 `JwtInterceptor`、以及 Redis 白名单 key `access:{userId}` / `refresh:{userId}`。
- 登录防爆破：Redis 计数失败次数，5 次锁 30 分钟。
- 服务注册到 Nacos（arena-auth-service），网关按 `/api/user/**` 路由过来。

## 关键文件

- `backend/arena-auth-service/src/main/java/com/charles/interview/arena/AuthApplication.java`
- `backend/arena-auth-service/src/main/java/com/charles/interview/arena/admin/controller/UserController.java`
- `backend/arena-auth-service/src/main/java/com/charles/interview/arena/admin/service/UserService.java`
- `backend/arena-auth-service/src/main/java/com/charles/interview/arena/admin/service/impl/UserServiceImpl.java`
- `backend/arena-common/src/main/java/com/charles/interview/arena/common/JwtUtil.java`
- `backend/arena-common/src/main/java/com/charles/interview/arena/common/JwtInterceptor.java`
- `backend/arena-auth-service/src/main/resources/application.yaml`

## 实现要点

### 1. 接口清单（UserController，/api/user）

| 接口 | 方法 | 鉴权 | 说明 |
|---|---|---|---|
| /register | POST | 白名单 | UserRegisterDTO 校验 → UserVO |
| /login | POST | 白名单 | UserLoginDTO → LoginVO（双 token + userInfo） |
| /refresh | POST | 白名单 | `@RequestParam String refreshToken` → 新 accessToken |
| /logout | POST | 需登录 | 从 request attribute 取 userId，删双白名单 |
| /me | GET | 需登录 | 当前用户信息 UserVO |

userId 的获取方式统一是 `(Long) request.getAttribute("userId")`——由 JwtInterceptor 校验后写入，Controller 不自己解析 token。

### 2. 注册与密码（UserServiceImpl 实测）

- 用户名查重：`lambdaQuery().eq(User::getUsername, username).count()`，重复抛 PARAMS_ERROR。
- 密码用 **BCryptPasswordEncoder**（spring-security-crypto，只引 crypto 不引整个 Security，避免默认安全过滤链接管所有接口）。
- DTO→Entity 用 `BeanUtils.copyProperties`，插入后 id 自动回填再转 UserVO（不回传密码字段）。

### 3. 登录失败限流

```java
private static final String LOGIN_FAIL_PREFIX = "login:fail:";
private static final int MAX_FAIL_COUNT = 5;
private static final int FAIL_LOCK_MINUTES = 30;
```

流程：先查 `login:fail:{username}` ≥5 直接拒绝；密码错误 `increment`，**首次失败才 expire 30 分钟**（`newCount == 1` 时设置，避免每次失败刷新 TTL 导致永锁）；登录成功 `delete` 清零。

### 4. 双 Token 设计（JwtUtil）

| Token | 有效期 | claims | Redis key | TTL |
|---|---|---|---|---|
| accessToken | 2 小时（7200*1000ms） | subject=userId, username, type=access | access:{userId} | 2h |
| refreshToken | 7 天 | subject=userId, username, type=refresh | refresh:{userId} | 7d |

```java
String accessToken = JwtUtil.generateAccessToken(user.getId(), user.getUsername());
String refreshToken = JwtUtil.generateRefreshToken(user.getId(), user.getUsername());
stringRedisTemplate.opsForValue().set(ACCESS_TOKEN_PREFIX + user.getId(), accessToken, 2, TimeUnit.HOURS);
stringRedisTemplate.opsForValue().set(REFRESH_TOKEN_PREFIX + user.getId(), refreshToken, 7, TimeUnit.DAYS);
```

**JWT 无状态 + Redis 白名单有状态**的组合：JWT 负责防篡改与携带身份，Redis 负责「可撤销」——登出删 key 后，未到期的 JWT 也立即失效。每用户单 key 意味着**新登录挤掉旧 token**（单端在线语义）。

### 5. 刷新与登出

refreshToken 流程（UserServiceImpl.refreshToken）：解析 JWT → 校验 `type=refresh` → 与 Redis `refresh:{userId}` 逐字节比对 → 查用户存在 → **只签发新 accessToken，refreshToken 原样返回不变**（不滚动续期，7 天硬上限后必须重登）。
logout：删除 `access:{userId}` 和 `refresh:{userId}` 两个 key，双 token 同时作废。

### 6. 下游二次校验（common JwtInterceptor）

注册在 `WebMvcConfigure.addInterceptors`，拦截 `/**`。非白名单请求：取 Authorization（兼容 Bearer 前缀）→ JwtUtil.parseToken → 比对 Redis `access:{userId}` → `request.setAttribute("userId", userId)`。同时把 userId 作为 origin 注入 Sentinel 上下文（`ContextUtil.enter(path, origin)` + `SphU.entry(path)`），afterCompletion 配对 exit 防 ThreadLocal 泄漏。白名单含 `/api/internal`（服务间接口改由 X-Internal-Token 校验，见文档 07）。

### 7. 轻量化启动

AuthApplication 用 scanBasePackages 限定 `common/config/exception/admin` 四包 + `@MapperScan("...mapper")`。pom 只有 arena-common、nacos-discovery、lombok——AI/ES/Kafka 在 common 中是 optional，不会传递进来，500m 容器足够跑。

## 配置说明

- `server.port: 8081`；MySQL `interview_arena` 库（user 表）；Redis db0。
- MyBatis-Plus 逻辑删除：`logic-delete-field: isDeleted`，1=已删 0=未删。
- `spring.config.import: optional:file:.env[.properties]` 本地注入凭证。
- 容器 `mem_limit: 500m`，JVM `-Xms256m -Xmx400m -XX:MaxMetaspaceSize=160m`。
- 网关限流 auth 路由 10 QPS 防撞库（第一道），本服务失败锁定是第二道。

### 8. token 签发源码（common JwtUtil）

```java
public static String generateAccessToken(Long userId, String username) {
    return Jwts.builder()
            .subject(String.valueOf(userId))
            .claim("username", username)
            .claim("type", "access")
            .issuedAt(new Date())
            .expiration(new Date(System.currentTimeMillis() + 7200 * 1000))
            .signWith(KEY)
            .compact();
}
```

refreshToken 同构，仅 `type=refresh`、过期时间 `7 * 24 * 3600 * 1000`。密钥为 HMAC-SHA 常量字符串（≥32 字符），网关独立持有同一份。

### 9. 登录完整时序（UserServiceImpl.login）

```
1. GET login:fail:{username} → ≥5 抛 FORBIDDEN（锁 30 分钟）
2. lambdaQuery 按 username 查 user → 不存在抛"用户名或密码错误"
3. BCrypt.matches 校验 → 失败：INCR failKey，首次失败 expire 30min
4. 成功：DELETE failKey
5. JwtUtil 生成 accessToken + refreshToken
6. SET access:{userId} 2h / refresh:{userId} 7d
7. 返回 LoginVO.builder().accessToken().refreshToken().userInfo(userVO)
```

注意第 2、3 步错误文案统一为「用户名或密码错误」，不区分用户不存在/密码错，防用户名枚举。

### 10. 刷新时序（refreshToken 不变式）

```
parseToken → 校验 type=refresh → 取 subject 为 userId
→ GET refresh:{userId} 与入参逐字节比对（不匹配即"已失效请重登"）
→ getById 确认用户仍存在
→ 只生成新 accessToken 并覆盖 access:{userId}（2h）
→ LoginVO 返回新 access + 原 refresh
```

## 面试怎么讲

**Q1：JWT 不是无状态吗，为什么还要 Redis？**
答：纯 JWT 无法主动撤销——登出、改密、封号后旧 token 在到期前仍有效。我们用「JWT 携带身份 + Redis 白名单存当前有效 token」组合：校验时要求请求 token 与 Redis 值完全相等，登出删 key 即全网失效（网关和下游同时拒绝）。代价是每次请求多一次 Redis GET，换来可撤销性和单端在线控制，这是典型的有状态化取舍。

**Q2：双 Token 怎么协作？为什么 refresh 不换 refreshToken？**
答：accessToken 2h 短命高频使用，refreshToken 7d 长命只在 /refresh 出现，暴露面小。accessToken 过期后前端拿 refreshToken 换新，Redis 比对防伪造。我们不滚动续期 refreshToken：7 天是会话硬上限，到期强制重登，安全边界清晰；滚动续期体验更好但被盗后可无限续命，MVP 选择保守方案。

**Q3：登录失败锁定为什么只在第一次失败时设置过期时间？**
答：如果每次失败都 expire 30 分钟，持续攻击会让锁永不解除（变相 DoS 合法用户）；只在计数从 0→1 时设 TTL，窗口固定 30 分钟，到期自动解锁重新计数。配合网关 auth 路由 10 QPS 限流，形成「频率限制 + 次数锁定」两层防爆破。

## 复习检查清单

- [ ] 能默写五个接口路径与各自鉴权要求
- [ ] 记住双 Token 参数：2h/7d、type claim、access:/refresh: 前缀
- [ ] 能讲清「JWT + Redis 白名单」解决的撤销问题与单端在线副作用
- [ ] 能解释失败锁定 TTL 只设一次的细节（newCount == 1）
- [ ] 知道 BCrypt 来自 spring-security-crypto 而非完整 Security starter 的原因
- [ ] 能说明 JwtInterceptor 中 Sentinel entry/exit 必须配对的 ThreadLocal 问题
