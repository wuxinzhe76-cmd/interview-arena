# 07 - Feign 跨服务契约

> 面试服务访问题库数据的唯一同步通道：QuestionServiceClient → InternalApiController。
> DTO 契约收敛在 arena-common model/dto/internal，共享密钥鉴权，四个调用点全部改造。

---

## 职责定位

- 落实微服务边界：**题目数据访问只发生在题库服务**。面试服务不再直连题库域 Service/Mapper，抽题 SQL、混合检索链路整体下沉到题库服务。
- 契约集中管理：请求/响应 record 放 common，两端引用同一份类，编译期保证口径一致。
- 服务间鉴权：不走用户 JWT，用 `X-Internal-Token` 共享密钥（环境变量 INTERNAL_TOKEN）。
- Python 侧对应物：httpx 直调内部 REST 接口（tutor→job），透传可信头。

## 关键文件

- `backend/arena-interview-service/.../agent/client/QuestionServiceClient.java`
- `backend/arena-interview-service/.../agent/client/FeignInternalConfig.java`
- `backend/arena-question-service/.../admin/controller/InternalApiController.java`
- `backend/arena-common/.../model/dto/internal/QuestionPickRequest.java`
- `backend/arena-common/.../model/dto/internal/RetrievalRequest.java`
- `backend/arena-common/.../model/dto/internal/RetrievalItem.java`
- `backend/arena-common/.../model/dto/internal/MasteryItem.java`
- `backend/arena-common/.../common/JwtInterceptor.java`（白名单放行 /api/internal）
- 调用点：`.../agent/tool/impl/PickQuestionTool.java`、`GetQuestionDetailTool.java`、`RetrieveKnowledgeTool.java`、`.../agent/mcp/McpInterviewTools.java`
- Python 对照：`services-python/arena-deeptutor-service/app/services/gap_service.py`、`services-python/arena-job-service/app/routers/targets.py`

## 实现要点

### 1. 契约表（QuestionServiceClient ↔ InternalApiController）

| Feign 方法 | HTTP | 路径（path=/api/internal） | 请求 | 响应 data |
|---|---|---|---|---|
| getQuestion(id) | GET | /question/{id} | 路径参数 | Question（含参考答案） |
| pickQuestion(req) | POST | /question/pick | QuestionPickRequest | Question（可能 null） |
| listQuestions(keyword, limit) | GET | /question/list | query 参数，limit 默认 10 上限 100 | List\<Question\> |
| hybridRetrieve(req) | POST | /retrieval/hybrid | RetrievalRequest | List\<RetrievalItem\> |
| （Python/预留）mastery | GET | /mastery/{userId} | 路径参数 | List\<MasteryItem\>（Gap 分析数据源） |

统一包 `BaseResponse<T>`（code/data/message），Feign 解码后调用方判 `resp != null ? resp.getData() : null`。

> **实测坑（必修）**：`BaseResponse` 原来只有 `@AllArgsConstructor`，服务端序列化正常，但 Feign 客户端 Jackson 反序列化直接抛 `InvalidDefinitionException: no Creators, like default constructor`——补 `@NoArgsConstructor` 才通。跨服务 DTO 一律保证无参构造。
>
> **依赖倒置适配器**：common 的 `MultiStrategyMemoryRetriever` 依赖 `KnowledgeRetriever` 接口，单体时代由题库域 `HybridRetriever` 实现；拆分后面试服务 classpath 没有实现类会启动失败。解法：面试服务写 `FeignKnowledgeRetriever implements KnowledgeRetriever`（agent/client/），经 Feign 调混合检索接口并把 `RetrievalItem` 还原为 Spring AI `Document`，失败降级空列表。接口在 common、实现各归其主，这是 DIP 在微服务拆分中的标准用法。

### 2. DTO 契约（common model/dto/internal，Java record）

```java
public record QuestionPickRequest(Integer mode, Long bankId, List<Long> excludeIds, String topic) {}
public record RetrievalRequest(String query, Integer topK) {}
public record RetrievalItem(Long questionId, String title, String content,
                            String answer, List<String> tags, Double score) {}
public record MasteryItem(Long questionId, String title, List<String> tags,
                          Double masteryScore, Integer reviewCount) {}
```

语义写在注释里：topic 非空优先标题模糊匹配（记忆驱动薄弱点出题）；否则 mode=1 指定题库（bankId 必填）、2 全库随机；excludeIds 排除本场已考题。MasteryItem 分数映射 mastered=1.0 / learning=0.5 / weak=0.2 / 其他=0.3。**放 common 而不是各自复制**：两端编译期绑定同一类，字段改名立刻双边报错。

### 3. Feign 客户端声明与密钥注入

```java
@FeignClient(name = "arena-question-service", contextId = "questionServiceClient",
        path = "/api/internal", configuration = FeignInternalConfig.class)
public interface QuestionServiceClient { ... }
```

- `name` = Nacos 服务名 → LoadBalancer 解析实例（pom 引 spring-cloud-starter-openfeign + loadbalancer）。
- `contextId` 避免同服务多 client 时 Bean 名冲突。
- FeignInternalConfig（不加 @Configuration，仅作为该 client 的局部配置）：

```java
@Bean
public RequestInterceptor internalTokenInterceptor() {
    return template -> template.header("X-Internal-Token", internalToken);
}
```

启动类 `@EnableFeignClients(basePackages = "com.charles.interview.arena.agent.client")` 精确扫描。超时按服务配置：connect 5000ms / read 30000ms（检索+精排可能较慢）。

### 4. 服务端鉴权链（两道配合）

① common JwtInterceptor 白名单新增 `"/api/internal"`——内部接口不带用户 JWT，直接放行；② InternalApiController 每个端点 `@RequestHeader("X-Internal-Token")` + `checkToken`：

```java
private void checkToken(String token) {
    if (token == null || !token.equals(internalToken)) {
        throw new BusinessException(ErrorCode.FORBIDDEN_ERROR.getCode(), "内部接口密钥无效");
    }
}
```

密钥两端同源：`${INTERNAL_TOKEN:arena-internal-2026}`，compose 给 question/interview/Python 服务注入同一环境变量。注意 `/api/internal` **不在网关路由表内**（网关只路由公开前缀），外部流量到不了内部接口，密钥是纵深防御的第二道。

### 5. 四个调用点改造前后对比

| 调用点 | 改造前（单体） | 改造后 |
|---|---|---|
| PickQuestionTool | 注入 QuestionService/QuestionBankQuestionMapper，本地拼 LambdaQueryWrapper + ORDER BY RAND() | SQL 三级策略下沉到题库服务 /question/pick；工具只传 mode/bankId/excludeIds/topic，保留记忆驱动与工作记忆更新逻辑 |
| GetQuestionDetailTool | questionService.getById(id) | questionServiceClient.getQuestion(id)；@Cacheable question:detail 缓存保留在调用方 |
| RetrieveKnowledgeTool | 本地 HybridRetriever.retrieve + RerankService.rerank | 检索+精排整体在题库服务 /retrieval/hybrid，工具只传 query/topK=5 |
| McpInterviewTools | getQuestionDetail/listQuestions 直查题库 Service | 改走 client.getQuestion / client.listQuestions；getInterviewHistory/getSessionInfo 属面试域仍直查 |

改造原则：**数据访问逻辑跟着数据属主走，业务编排留在调用方**。PickQuestionTool 的「记忆驱动出题 + 工作记忆一致性更新」是面试域逻辑，留在面试服务；「怎么抽题」是题库域逻辑，下沉。

### 6. Python 侧的服务间同步调用（对照）

tutor 的 gap_service.fetch_target_payload 用 httpx 调 job 服务 `GET /api/job/internal/target/{user_id}`，透传 `X-Trace-Id` / `X-User-Id` 可信头，10s 超时，失败抛 BusinessException。该内部路径同样不在网关 `/api/job/**` 的对外语义里暴露给前端使用（供服务间拉取结构化 JD）。

## 配置说明

- `INTERNAL_TOKEN` 环境变量：compose 中 `${INTERNAL_TOKEN:-arena-internal-2026}`，生产应改强随机值。
- Feign 超时：`spring.cloud.openfeign.client.config.arena-question-service.connect-timeout: 5000 / read-timeout: 30000`。
- 网关路由表不含 /api/internal → 外部不可达；服务端口未映射宿主机 → 只能容器网络内互访。
- LoadBalancer 依赖 Nacos 实例列表，题库服务下线时 Feign 抛连接异常，工具层 catch 返回 ToolResult.failure（检索）或降级随机（抽题记忆链路）。

### 7. 改造后调用代码实样（PickQuestionTool）

```java
// 薄弱点主题出题：题库服务内部接口按 topic 模糊匹配
var resp = questionServiceClient.pickQuestion(
        new QuestionPickRequest(null, null, null, worst.getTopic()));
Question q = resp != null ? resp.getData() : null;

// 通用抽题（经 Feign 调题库服务，题目数据访问不越服务边界）
private Question pickQuestion(InterviewModeEnum mode, Long bankId, Set<String> excludeIds) {
    List<Long> ids = excludeIds.stream().map(Long::parseLong).toList();
    var resp = questionServiceClient.pickQuestion(
            new QuestionPickRequest(mode.getValue(), bankId, ids, null));
    return resp != null ? resp.getData() : null;
}
```

excludeIds 来自面试服务自己的工作记忆 `memoryFacade.getUsedQuestions(sessionId)`——会话状态留在调用方，正交于下沉的数据逻辑。

### 8. Python httpx 内部调用实样（gap_service.fetch_target_payload）

```python
url = f"{settings.job_service_url}/api/job/internal/target/{user_id}"
async with httpx.AsyncClient(timeout=10) as client:
    resp = await client.get(url, headers={
        "X-Trace-Id": get_trace_id(), "X-User-Id": str(user_id),
    })
    resp.raise_for_status()
    body = resp.json()
if body.get("code") != 0 or not body.get("data"):
    raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "请先在招聘服务锁定目标岗位")
```

与 Java Feign 对照：Feign 有声明式接口 + LoadBalancer + RequestInterceptor；Python 用 httpx 手写 URL + 可信头，响应同为 BaseResponse 形态（code/data/message），跨语言口径一致。

## 面试怎么讲

**Q1：为什么用共享密钥而不是把用户 JWT 透传给内部接口？**
答：内部调用的主体是「服务」不是「用户」。透传用户 JWT 会让题库服务耦合认证逻辑，且系统触发的调用（如记忆驱动抽题）没有用户请求上下文。X-Internal-Token 标识服务身份，配合网络隔离（内部路径不出网关、端口不映射）双保险。更完善的方案是 mTLS 或服务级 OAuth client_credentials，MVP 用共享密钥够用。

**Q2：DTO 为什么放 common 而不是各自定义或引 API 包？**
答：两端引用同一 record，字段增删编译期即报错，杜绝「服务端改了字段客户端不知道」的漂移。独立 API 包（contract-first）在多团队时更规范，但单仓五模块下 common 的 dto/internal 子包就是最低成本的契约层。注意 common 只放纯数据 record，不放 Feign 接口——接口属于调用方，避免题库服务反向依赖调用语义。

**Q3：抽题逻辑下沉后，面试服务会不会退化成薄壳？**
答：不会。下沉的是「数据怎么取」（SQL、检索、精排），保留的是「业务怎么编排」：薄弱点画像驱动、excludeIds 会话状态、withoutAnswer 防泄露、工作记忆一致性更新，这些都在面试服务的工具层。边界口诀：**数据访问跟属主，业务决策跟场景**。

## 复习检查清单

- [ ] 能默写契约表四端点 + 四个 record 字段
- [ ] 能讲 @FeignClient 的 name/contextId/path/configuration 四属性作用
- [ ] 记住鉴权两道：JwtInterceptor 白名单 /api/internal + checkToken 共享密钥
- [ ] 能对比四个调用点改造前后的依赖变化
- [ ] 能说出「数据访问跟属主，业务决策跟场景」的下沉原则
- [ ] 知道 Python tutor→job 的 httpx 内部调用与可信头透传
