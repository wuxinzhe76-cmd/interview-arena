# Interview Arena · 全模块工业级深度学习手册

> **定位**：这不是“项目功能说明书”，而是按**大厂后台 + AI Agent 工程面试标准**编写的逐模块深度学习教材。  
> **学习方法**：每一章固定拆为三部分——**① 工业级通用原理（面试官考的底层） → ② 本项目真实落地与源码路径（你项目怎么写的） → ③ 生产踩坑与面试深挖追问**。  
> **适用架构版本**：Java 21 / Spring Boot 3.5.15 / Spring Cloud 2025（5 模块）+ Python 3.11 / FastAPI / ARQ（`arena-job-service`）+ 官方 `HKUDS/DeepTutor`（统一网关 SSO 集成）+ Next.js 14 + ES 8.11 + Kafka KRaft + Nacos + Redis + MySQL。

---

## 目录
1. [模块一：工业级网关层（arena-gateway + Nginx）](#模块一工业级网关层arena-gateway--nginx)
2. [模块二：统一认证与多端安全（arena-auth-service）](#模块二统一认证与多端安全arena-auth-service)
3. [模块三：智能面试 Agent 主流程、ReAct 与 Harness 五层护栏（arena-interview-service）](#模块三智能面试-agent-主流程react-与-harness-五层护栏arena-interview-service)
4. [模块四：记忆系统全解——三层 Agent 记忆 + FSRS-5 遗忘曲线 + 复习 Agent](#模块四记忆系统全解三层-agent-记忆--fsrs-5-遗忘曲线--复习-agent)
5. [模块五：工业级混合 RAG 管道与在线判题（arena-question-service）](#模块五工业级混合-rag-管道与在线判题arena-question-service)
6. [模块六：异构微服务与官方 HKUDS/DeepTutor 统一网关 SSO 集成](#模块六异构微服务与官方-hkudsdeeptutor-统一网关-sso-集成)
7. [模块七：Kafka 统一消息总线与求职学习闭环](#模块七kafka-统一消息总线与求职学习闭环)
8. [模块八：跨语言全链路可观测性与 4C16G 生产资源治理](#模块八跨语言全链路可观测性与-4c16g-生产资源治理)

---

## 模块一：工业级网关层（`arena-gateway` + `Nginx`）

### 1.1 工业界为什么要做「Nginx + 业务网关」两级架构？
- **L4/L7 边缘层（Nginx）**：擅长静态资源分发（`/_next/static/` 强缓存 + gzip）、TLS 终结、WAF 基础防护、连接复用与 **SSE 缓冲控制**。
- **业务网关层（Spring Cloud Gateway · WebFlux / Netty）**：与注册中心（Nacos）联动实现 `lb://` 服务发现与负载均衡；基于非阻塞异步事件循环承载高并发长连接；统一承接 **IP 黑白名单 → JWT 鉴权 → 多端适配 → Sentinel 限流熔断 → TraceId 注入**，让所有下游 Java/Python 微服务彻底“端无关、免重复鉴权”。

### 1.2 工业级限流核心算法与 Sentinel 实践
面试必考的 **4 种经典限流算法** 必须吃透：

| 算法 | 核心思想 | 优点 | 缺点 / 边界坑 | 工业适用场景 |
|---|---|---|---|---|
| **固定窗口（Fixed Window）** | 统计单位时间（如 1s）内计数器 | 实现极简（Redis `INCR + EXPIRE`） | **临界突刺问题**：第 0.99s 来 100 次 + 第 1.01s 来 100 次，0.02s 瞬间承受 2 倍流量 | 粗粒度日配额、简单防刷 |
| **滑动窗口（Sliding Window）** | 把 1 秒拆成多个小格（如 Sentinel 默认 2 个 500ms `LeapArray` 环形数组） | 消除窗口边界双倍突刺 | 内存随精度增加略升 | **Sentinel 默认 QPS 统计**、精确统计接口异常率 |
| **漏桶（Leaky Bucket）** | 请求进队列，以**恒定速率**匀速流出 | 流量绝对平滑，保护脆弱下游 | **无法应对合法突发流量**，队列满直接丢弃 | Sentinel 匀速排队（`CONTROL_BEHAVIOR_RATE_LIMITER`）、削峰写库 |
| **令牌桶（Token Bucket）** | 按固定速率往桶里放令牌，请求拿令牌放行，桶满则弃多余令牌 | **既限平均速率，又允许一定突发（burst）** | 突发上限需结合下游承载评估 | **网关 API 限流首选**（Spring Cloud Gateway / Sentinel WarmUp） |

**分布式限流 vs 单机限流**：
- 单机限流（Sentinel 默认内存滑动窗口）：零网络延迟（微秒级），适合网关节点数固定、按「总配额 ÷ 节点数」均摊。
- 分布式限流（Redis + Lua 令牌桶 / Sentinel Token Server 集群流控）：精确全局配额，适合严格按用户/租户全局扣减的场景（本项目 `TokenBudget` 即采用 Redis Lua 原子扣减）。

### 1.3 网关过滤器链执行顺序（本项目源码剖析）
在 Spring Cloud Gateway 中，`GlobalFilter` 按 `Ordered.getOrder()` **从小到大** 执行，**请求进来的顺序和响应回去的顺序呈洋葱模型**：

```text
Client -> Nginx (关 SSE 缓冲/静态缓存)
  -> [Order = -200] IpAccessControlGlobalFilter  // 1. 剥离伪造头 -> 静态+Redis 白名单直通 / 黑名单 403 拦截
  -> [Order = -100] JwtAuthGlobalFilter          // 2. 注入 X-Trace-Id -> 剥离外部 X-User-Id -> 验签+Redis白名单 -> 注入可信 X-User-Id
  -> [Order = -90]  ClientTypeGlobalFilter       // 3. 归一化 X-Client-Type(web/app/wechat_mp) -> 注入分页上限/精简模式头
  -> [Sentinel]     SentinelGatewayFilter        // 4. 路由级 QPS + 单 IP 热点防刷 + 慢调用/异常比例熔断降级
  -> [Routing]      NettyRoutingFilter           // 5. Nacos lb:// 路由转发至 Java / Python 微服务
```

**本项目关键源码位置与工程细节**：
1. **IP 黑白名单（两层架构 + 故障 Fail-Open）**：
   - 源码：`backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/filter/IpAccessControlGlobalFilter.java`
   - **真实 IP 提取防伪造**：优先解析 `X-Forwarded-For` 首段 → `X-Real-IP` → `RemoteAddress`；每次请求先 `remove` 外部伪造的 `X-Gateway-Whitelisted` 与 `X-Client-Real-Ip` 再写入可信值。
   - **两层名单**：本地静态配置（`gateway.access.whitelist/blacklist`，毫秒级零 IO）+ Redis Set 动态热更新（`gateway:ip:whitelist` / `gateway:ip:blacklist`，运维 `SADD` 即时封禁攻击 IP 无需重启网关）。
   - **容错原则（Fail-Open）**：Redis 查询设定 **500ms 超时**，超时或宕机自动 `onErrorResume` 回退静态名单，绝不因 Redis 抖动导致全站 500。
2. **Sentinel 三层流控与熔断降级**：
   - 源码：`backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/config/SentinelGatewayConfig.java`
   - **路由级分级限流**：LLM 昂贵接口严格限流（`arena-tutor-route` 3 QPS、`arena-interview-route` 5 QPS、`arena-job-route` 5 QPS），防撞库（`arena-auth-route` 10 QPS），读多写少放宽（`arena-question-route` 50 QPS）。
   - **单 IP 热点参数防刷**：通过 `GatewayParamFlowItem(PARAM_PARSE_STRATEGY_CLIENT_IP)` 对登录（3 QPS/IP）、面试（2 QPS/IP）、学习（2 QPS/IP）做单 IP 隔离，防止单个恶意脚本打满全站配额。
   - **熔断降级（`DegradeRule`）**：对 LLM/Python 路由配置「异常比例 ≥ 50%（10s 内至少 5 次）熔断 15s」；对题库路由配置「慢调用 > 3s 比例 ≥ 60% 熔断 10s」。
   - **差异化降级拦截响应**：`GatewayCallbackManager.setBlockHandler` 区分 `DegradeException`（返回 **HTTP 503 + code 50300**「下游服务繁忙，已触发熔断降级」）与限流异常（返回 **HTTP 429 + code 40300**「请求过于频繁」）。
3. **JWT 鉴权与白名单可选登录态**：
   - 源码：`backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/filter/JwtAuthGlobalFilter.java`
   - **防身份伪造**：无论是否白名单，一律先 `remove("X-User-Id")`、`remove("X-User-Roles")`，防止攻击者在请求头里手动伪造 `X-User-Id: 1` 越权。
   - **白名单可选登录态**：公开题库接口未登录可浏览，但如果携带了有效 Token 仍静默解析并注入 `X-User-Id`，让列表页能正确显示“我学会了 / 复习次数”个性化徽标。
   - **非阻塞 Redis**：WebFlux 基于少量 Netty EventLoop 线程，严禁使用阻塞式 `StringRedisTemplate`，必须使用 `ReactiveStringRedisTemplate`（基于 Lettuce 异步 IO）。
4. **SSE 流式长连接三层防断流**：
   - Nginx（`nginx/nginx.conf`）：精确匹配流式路径关闭 `proxy_buffering off`、`proxy_cache off`，读超时拉到 `3600s`；
   - Gateway（`application.yaml`）：`httpclient.response-timeout: 120s`，Reactor Netty 原生流式透传；
   - Python 服务端（`chat.py`）：显式返回响应头 `X-Accel-Buffering: no`。

### 1.4 高频面试追问
- **Q1：Spring Cloud Gateway 为什么不能用阻塞式 Redis/JDBC？**
  答：Gateway 底层是 Netty Reactor 模型（默认工作线程数 = CPU 核数）。如果在 Filter 中执行阻塞 IO，会把极少数的 EventLoop 线程全部占满，导致整个网关雪崩。因此鉴权查白名单和 IP 黑名单都必须用 `ReactiveStringRedisTemplate` 返回 `Mono`。
- **Q2：限流和熔断降级有什么本质区别？**
  答：限流是**保护自己不被外部流量打死**（入口控制，依据 QPS/并发数）；熔断降级是**防止故障下游把调用方线程池拖垮**（依据下游 RT 慢调用比例或异常比例，快速失败进入 OPEN 状态，冷却后 HALF-OPEN 探测恢复）。
- **Q3：网关如何防止客户端伪造 `X-Forwarded-For` 绕过 IP 黑名单？**
  答：生产环境中仅在最外层可信 Nginx 处覆盖/追加 `$remote_addr`，或者在网关层只取受信任代理跳数之后的 IP；同时所有内部头（`X-User-Id`、`X-Gateway-Whitelisted`）在进入网关第一跳时强制先删除再由网关写入。

---

## 模块二：统一认证与多端安全（`arena-auth-service`）

### 2.1 工业级双 Token 机制（Access + Refresh）
- **为什么不用纯无状态单 JWT？** 纯 JWT 一旦签发在过期前无法主动吊销（登出/改密码/封号/踢下线都会失效）。
- **本项目的工程折中（JWT + Redis 白名单）**：
  - `accessToken`（2h）：JWT 携带 `sub=userId`、`type=access`，同时写入 Redis `access:{userId} = token`；登出或异地重新登录直接覆盖/删除该 Key，旧 Token 立即作废。
  - `refreshToken`（7d）：仅用于 `/api/user/refresh` 换新双 Token，减少高频接口暴露长效凭证风险。
  - 密码存储：BCrypt 加盐哈希（抗彩虹表 + 慢哈希防暴力破解）；登录失败计数防撞库（连续 5 次锁定 30 分钟）。

### 2.2 源码位置
- `backend/arena-auth-service/src/main/java/com/charles/interview/arena/admin/controller/UserController.java`
- `backend/arena-auth-service/src/main/java/com/charles/interview/arena/admin/service/impl/UserServiceImpl.java`
- `backend/arena-common/src/main/java/com/charles/interview/arena/common/JwtUtil.java`

---

## 模块三：智能面试 Agent 主流程、ReAct 与 Harness 五层护栏（`arena-interview-service`）

### 3.1 核心架构哲学：为什么不用纯自主 ReactAgent，而用「确定性状态机 + 受控 ReAct」？
工业级 Agent 的第一条铁律：**把流程控制权从模型手里拿回代码手里**。
- **确定性步骤（代码强制执行，模型无权跳过）**：会话分布式互斥锁、防注入清洗、目标漂移拦截、每轮必写 MySQL + Redis 记忆、轮次推进、循环检测、参考答案泄露检测、输出监控、硬性换题/结束裁决、结束发 Kafka 报告事件。
- **非确定性决策（委托给 ReAct 循环）**：在受限工具白名单（`getQuestionDetail` / `pickQuestion` / `getWeakPoints`）和 `MAX_STEPS=5` 硬上限下，由模型评估候选人回答深度、决定追问话术与掌握度打分。

### 3.2 面试 Agent 完整主流程（一步步对照源码）

源码：`backend/arena-interview-service/src/main/java/com/charles/interview/arena/agent/orchestration/interviewer/InterviewOrchestrator.java`

#### ① 开始面试 `startInterview(dto, userId)`
1. **双模式上下文策略路由（`InterviewContextStrategy`）**：
   - `Mode 1`（指定题库） / `Mode 2`（大厂随机）：常规抽题；
   - `Mode 3`（**JD + 简历实战压测**，`JdResumeInterviewStrategy`）：调 Python `arena-job-service` 内部接口 `/api/job/internal/target/{userId}` 拉取目标 JD 技能树 + 简历技能/项目 → 计算加权 Skill Gap（JD 高频要求但简历未覆盖）→ 生成压测上下文 Prompt 与优先主题列表；
   - `Mode 4`（**简历 + 题库/FSRS 融合查漏**，`ResumeBankInterviewStrategy`）：按 **顽固薄弱点（语义记忆） > FSRS 逾期未复习题（Feign 调 `arena-question-service` `/api/internal/memory/overdue/{userId}`） > 简历技术栈高频八股** 三级优先级组装上下文。
2. 创建 `interview_session(status=0)` 并将策略上下文写入 Redis（`interview:strategy:ctx:{sessionId}`，TTL 2h）。
3. 调用 `PickQuestionTool` 抽首题：按「FSRS 逾期题号 → JD Gap 主题 → 顽固薄弱点 → 随机」顺序出题，**返回前调用 `withoutAnswer()` 抹除参考答案**，防止工具结果回灌 Prompt 导致答案泄露。
4. 单次确定性生成开场白（不走 ReAct 省 Token），双写 MySQL + Redis 工作记忆。

#### ② 每轮提交回答 `answerInterview(dto, userId)` —— 10 步闭环
1. **分布式会话互斥锁（`DistributedSessionLock`）**：Redis `SET arena:lock:interview:session:{sid} {uuid} NX PX 30000` 加锁（3s 等待失败快速拒绝），防止用户双击导致并发重复抽题与轮次错乱；释放时走 **Lua 脚本比对 UUID token**，防锁超时后误删他人锁。
2. **输入安全护栏（`InputSanitizer`）**：12 类中英文 Prompt Injection 正则清洗 + 控制字符剥离。
3. **目标漂移拦截（`GoalDriftDetector`）**：零成本正则识别候选人试图把面试官带偏成“知识讲解器”（如“什么是 HashMap 给我讲讲”）。第 1 次警告、第 2 次强制换题；**漂移对话落库 MySQL 但不写 Redis 对话历史**，防污染 LLM 上下文。
4. **即时落库与状态推进**：`MemoryFacade.rememberTurn` 写入情景记忆与工作记忆；`AgentStateStore` 独立维护总轮次与本题追问轮次（**Memory 与 State 严格分离**）。
5. **循环检测（`LoopDetector`）**：连续复读（如连续 3 次“不知道”）或 Ping-Pong 模式直接触发代码兜底换题。
6. **加载题目与规划软约束**：`GetQuestionDetailTool`（带 `@Cacheable` Redis 30m 缓存）取题；`PlanningService.renderActionsForPrompt(state)` 告诉模型当前合法动作集。
7. **受控 ReAct 决策循环（`ReActExecutor`，`MAX_STEPS=5`）**：
   - 将 Redis 中的双模式策略上下文（JD Gap / 简历项目 / FSRS 薄弱点）+ 最近 10 条滑动窗口历史 + 当前回答拼装任务；
   - 每步先查 **Redis Lua `TokenBudget`** 预算，再用 **`CircuitBreaker`** 包裹 `LlmInvoker` 调用；
   - 执行工具时 **`sessionId` 和 `userId` 强制由 Java 代码注入 `ToolInput`**，模型无法伪造身份越权；
   - 工具返回经 `ToolResultSanitizer` 脱敏/截断/标记 `UNTRUSTED` 防间接注入，Observation 限 2000 字符回灌 Scratchpad。
8. **输出护栏**：参考答案泄露检测（`isAnswerLeaked`）+ `OutputMonitor`（长度/重复/异常堆栈兜底）。
9. **硬约束裁决（`PlanningService` + `ThreeLayerController`）**：单题追问 > 3 轮强制 `NEXT_QUESTION`；总轮次 ≥ 10 强制 `END_INTERVIEW`；模型已调 `pickQuestion` 时自动对齐状态防指令矛盾。
10. **结束副作用**：`status -> 1` → 异步发 Kafka `arena.interview.report.ready` → 清理 Redis 短期态/锁/预算/漂移计数 → `KafkaReportConsumer` 异步触发 **记忆整合（工作→情景→语义）** + **`PdfReportService` 结构化评估入库 `interview_report` 表并置 `status=2`**。

### 3.3 Harness 五层工程护栏速查表

| 层级 | 职责 | 本项目核心类 | 解决的真实故障 |
|---|---|---|---|
| **L1 上下文组装** | 控窗口、防遗忘、分三态 | `MemoryFacade` / `AgentStateStore` / `ContextAssembler` | 对话过长爆上下文、状态依赖摘要失真 |
| **L2 工具与模型治理** | 熔断、降级、防雪崩 | `CircuitBreaker` / `FallbackChain` / `LlmConfig`(独立降级模型) | 通义千问抖动拖垮全站 |
| **L3 安全守卫** | 防注入、防泄露、权控 | `InputSanitizer` / `OutputMonitor` / `ToolResultSanitizer` / `ToolPermission` | Prompt 注入、间接注入、泄露参考答案 |
| **L4 反馈自修正** | 错分三类、结构化修复 | `StructuredErrorHandler` / `LlmInvoker`(三层校验+修复重试) / `ReflectionService` | 模型输出非法 JSON 导致反序列化崩盘 |
| **L5 熵与成本管理** | 防死循环、防烧 Token | `TokenBudget`(Redis Lua 三级原子扣减) / `LoopDetector` / `GoalDriftDetector` | Agent 死循环一夜烧干 API 余额 |

---

## 模块四：记忆系统全解——三层 Agent 记忆 + FSRS-5 遗忘曲线 + 复习 Agent

### 4.1 为什么要把 Memory、State、Context 三者分离？
- **Memory（管过去）**：跨会话历史、答题流水、用户知识画像、薄弱点。
- **State（管现在）**：当前面试阶段（`InterviewStage`）、当前题号、追问轮次、已用题集（存 `AgentStateStore`，是流程控制的唯一权威事实源）。
- **Context（管这一轮给 LLM 看什么）**：临时视图，不持久化，按预算裁剪后送入模型。

### 4.2 三层记忆架构 + 记忆整合（Consolidation）
| 记忆层 | 存储介质 | 生命周期 | 存什么 | 源码位置 |
|---|---|---|---|---|
| **工作记忆** | Redis List（最近 10 条 LTRIM） | 会话级（TTL 2h，结束即删） | 当前会话短期对话 | `WorkingMemoryService` |
| **情景记忆** | MySQL（`interview_record` / `review_attempt_log`） | 永久不可变流水 | 历次问答原文、评分、耗时 | `InterviewHistoryService` |
| **语义记忆** | MySQL（`user_knowledge_profile`）+ ES 向量 | 永久演进 | 知识点平均掌握度、顽固薄弱点（连续 2 次 <60） | `UserProfileService` / `ProfileUpdateService` |

**记忆整合时机**：面试结束经 Kafka 异步触发 `MemoryFacade.consolidate()`，由 `ProfileAnalyzer` 提取知识点掌握度，更新 MySQL 画像并将薄弱点向量化入 ES，反哺下次智能出题与 Quick Ask 个性化建议。

### 4.3 FSRS-5 遗忘曲线 + 行为信号分级 + ADD-only 读时推理（复习闭环）
源码：`backend/arena-question-service/src/main/java/com/charles/interview/arena/memory/`
1. **三种学习行为信号不等价处理**：
   - **弱信号（浏览心跳）**：页面 `visibilityState === 'visible'` 每 15s 上报，累计 ≥ 180s 仅标 Redis 候选，**不污染复习队列**；
   - **中信号（点击已背诵）**：立即建卡，但强制 `nextReviewAt = now + 1天`（**自我声明与客观验证分离**）；
   - **强信号（提交答案）**：LLM 客观评分（0~100）→ Java 确定性映射 FSRS 评级（`<40 Again / <70 Hard / <90 Good / ≥90 Easy`，防 Prompt 诱导满分）→ 乐观锁条件 UPDATE（`WHERE id=? AND version=?` 最多重试 3 次）更新 `user_memory_card` → 追加 `review_attempt_log` → 发 Kafka 异步抽取观察事实。
2. **FSRS-5 核心数学公式（`FsrsCalculator.java`，0 LLM 成本）**：
   - 留存率曲线：$$R(t, S) = \left(1 + \frac{19}{81}\cdot\frac{t}{S}\right)^{-0.5}$$
   - `Stability` $S$（天）：留存率降到 90% 所需天数；回忆成功按难度 $D$ 与当前遗忘程度放大 $S$；遗忘（Again）立即降回 `Relearning` 且 6 小时后重测。
3. **ES ADD-only 观察记忆 + KV Cache 友好组装**：
   - `MemoryExtractConsumer` 消费 Kafka 抽取最多 3 条原子事实（`topicEntity="大类::考点"`、`factType∈{BLIND_SPOT, MASTERED, PARTIAL}`），以确定性文档 ID `attemptId#seq` 幂等写入 ES `interview_memory_observation`（严禁覆盖旧事实）。
   - `MemoryObservationRetriever` 双路召回（BM25 时间衰减 `function_score` + 1024 维 kNN）→ Java 侧按 `topic_entity` 分组防挤占 → 按日期升序交给 `ReviewPromptAssembler`（Layer 1 字节级静态 System Prompt 保 KV Cache 命中 → Layer 2 画像+锚定题干+时间线 → Layer 3 滑动窗口），让大模型**读时推理**哪些旧盲区已被攻克。
4. **复习 Agent 连续会话（`ReviewSessionService.java`）**：
   - 采用确定性流水线而非自由 ReAct：取今日到期队列（逾期优先）→ 注入历史盲区时间线生成**场景变式提问（防机械背题干）** → 作答客观评分 → 更新 FSRS 间隔 → 自动推送下一题直到整场汇总。

---

## 模块五：工业级混合 RAG 管道与在线判题（`arena-question-service`）

### 5.1 高级 RAG 完整 7 步管道
源码：`backend/arena-question-service/src/main/java/com/charles/interview/arena/agent/rag/`
1. **语义缓存（`SemanticCache`）**：`SCAN` 游标非阻塞遍历（上限 500，替代危险的 `KEYS *`），余弦相似度 ≥ 0.95 直接命中返回；异常自动降级未命中。
2. **查询改写（`QueryRewriteTransformer`）**：口语化提问转标准技术检索词，并过滤 `<think>` 思考标签。
3. **双路混合召回（`HybridRetriever`）**：
   - 路 1：ES 8.11 `dense_vector`（1024 维 cosine，`text-embedding-v3`）Top-20；
   - 路 2：ES IK 分词 BM25 精确关键词 Top-20（弥补向量检索把 `HashMap` 混成 `ConcurrentHashMap` 的短板）；
   - **RRF 融合**：$\text{score}(d) = \sum_i \frac{1}{60 + \text{rank}_i(d)}$，无需调权重超参即可消除不同打分体系量纲差异。
4. **Cross-Encoder 精排（`RerankService`）**：调用 DashScope `gte-rerank` 对 Top-10 逐对精排取 Top-5（Bi-Encoder 召回快 + Cross-Encoder 精度高）。
5. **去重 + Lost-in-the-Middle 重排**：`DocumentDeduplicator` + `LostInTheMiddleRearranger` 把最高相关文档放首尾，缓解大模型中间位置注意力衰减。
6. **SSE 流式输出**：`/api/rag/chat/stream` 同步检索先推 `meta`（命中来源），生成阶段逐 token 推流。
7. **Quick Ask 智能路由**：`PerceptionService` 感知意图 → `ReActExecutor` 自主组合 `retrieveKnowledge` + `retrieveMemory`（Query-dependent RRF 融合 + Query-independent 画像摘要分离，彻底消除 RRF 噪声）+ `webSearch`（联网补充）→ 支持 `/api/rag/save-to-kb` 存入个人知识库。

### 5.2 Docker 隔离代码沙箱与 Kafka 异步判题
- `JudgeProducer` → Kafka `arena.judge.submit` → `JudgeConsumer` → `DockerCodeSandbox`：
  - 容器硬隔离：`--rm --cpus=1 --memory=256m --network=none` + 临时目录只挂载当前代码，超时强杀判 TLE，跑完立即清理临时目录。

---

## 模块六：异构微服务与官方 HKUDS/DeepTutor 统一网关 SSO 集成

### 6.1 为什么采用 Java + Python 异构微服务 + 官方开源系统统一网关集成？
- **Java（Spring Boot / Cloud）**：强类型、高并发稳定、治理生态成熟，承接统一网关、认证、题库/FSRS 状态机、面试 Harness。
- **Python（FastAPI / ARQ）**：AI 生态原生，适合非结构化网页抓取清洗与 JD/简历 LLM 抽取（`arena-job-service`）。
- **开源系统深度集成（`HKUDS/DeepTutor`）**：不重复造低质量轮子，直接以内网容器方式引入官方 `ghcr.io/hkuds/deeptutor:latest`，通过 **统一网关 Token Exchange SSO + JIT 账号预置 + Redis 会话联动吊销** 将其无缝纳入 Interview Arena 权限体系。
- **统一治理**：`services-python/common/` 封装 `nacos_registry.py`（5s 心跳 + 退出注销）、`kafka_bus.py`（aiokafka 后台退避重连 + 兼容 Java 二次 JSON 解码）、`es_client.py`（BM25+kNN RRF）、`observability.py`（统一 Span 上报），让 Spring Cloud Gateway 按 `lb://arena-job-service` 无差别路由。

### 6.2 `arena-job-service`（端口 8001，独立库 `db_job`）
- **JD 技能抽取（LLM + 词典双链路）**：抽取 `{name, level, weight(1-5)}` 技能树，LLM 不可用时降级 50+ 技能词典规则。
- **匹配度公式**：$0.7 \times \text{技能加权覆盖率} + 0.3 \times \text{向量语义相似度}$。
- **合规异步采集（ARQ + Redis）**：**SSRF 防护**（`getaddrinfo` 拒绝私网/回环/保留段 IP）+ **`robots.txt` 校验** + **单并发 2s 限速** + 队列不可用降级进程内异步任务。

### 6.3 官方 `HKUDS/DeepTutor` 统一网关 SSO 鉴权架构（核心工程亮点）
很多人在项目里内嵌开源系统时直接裸露端口、放开匿名访问，存在严重的越权与数据串号风险。本项目按工业级 **BFF + Gateway Token Exchange SSO** 方案落地：

```text
1. 用户登录 Interview Arena -> Redis 写入 access:{userId} = accessToken
2. 前端打开 /tutor -> POST /api/user/deeptutor/sso（携带 JWT，经 arena-gateway）
3. arena-auth-service (DeepTutorSsoService)：
   - 按 userId 确定性派生隔离账号 arena_u_{userId} 与 HMAC 密码
   - Fast Path 直接 POST http://hkuds-deeptutor:8001/api/auth/login 拿 dt_token
   - 首次登录走 JIT Provisioning：引导管理员登录 -> POST /api/auth/users 建号 ->
     PUT /api/auth/profile/password 自动清除 must_change_password -> 拿到 dt_token
   - 签发 60s 一次性 ticket 写入 Redis dt:sso:ticket:{ticket}（绑定 accessToken）
4. 前端 iframe 加载 http://<host>:3782/dt-sso/callback?ticket=...
5. Nginx :3782 注入 X-Gateway-Channel: deeptutor -> arena-gateway:8080
   (Nginx :80 显式清空 X-Gateway-Channel，杜绝外部伪造通道)
6. DeepTutorSsoGatewayFilter(Order=-110)：
   - 原子 GETDEL 消费 ticket -> 二次比对 Redis access:{userId} ->
     种植 HttpOnly Cookie（dt_token + arena_dt_uid + arena_dt_at）-> 302 跳转 /
   - 后续每次 HTML / API / WebSocket 请求实时校验 arena_dt_at == Redis access:{userId}
   - 一旦用户在 Interview Arena 登出（删除 access:{userId}），网关秒级 401 并清 Cookie
7. 路由分发：
   - Upgrade: websocket -> arena-deeptutor-ws-route (ws://hkuds-deeptutor:3782)
   - 普通 HTTP/SSE -> arena-deeptutor-route (http://hkuds-deeptutor:3782)
   - 复用 IpAccessControlGlobalFilter(-200) + Sentinel 路由/单 IP 限流与熔断降级
```

- **源码路径**：
  - 票据签发与 JIT 预置：`backend/arena-auth-service/.../admin/service/DeepTutorSsoService.java`
  - 网关 SSO 换 Cookie 与统一吊销：`backend/arena-gateway/.../gateway/filter/DeepTutorSsoGatewayFilter.java`
  - 前端内嵌工作区：`frontend/src/app/tutor/page.tsx`

---

## 模块七：Kafka 统一消息总线与求职学习闭环

### 7.1 为什么全栈收敛只留 Kafka（移除 RabbitMQ）？
1. **4C16G 内存治理**：砍掉 RabbitMQ 直接释放 ~400MB 内存与一套运维面；
2. **多消费者组广播天然契合闭环**：同一条 `arena.interview.report.ready` 事件被多个独立消费组同时消费互不干扰：
   - `arena-interview-report`（Java）：记忆整合 + 结构化报告入库；
   - `arena-job-service`（Python）：薄弱点命中 JD 技能扣减岗位匹配分，真实反映可投递就绪度。

### 7.2 闭环核心 Topic 清单
| Topic | 生产者 | 消费者 | 业务语义 |
|---|---|---|---|
| `arena.judge.submit` | `arena-question-service` | `JudgeConsumer` | 代码沙箱异步判题 |
| `arena.memory.extract` | `arena-question-service` | `MemoryExtractConsumer` | 提交答案异步抽取 ES 观察事实（幂等 `attemptId#seq`） |
| `arena.job.target.selected` | `arena-job-service` | 扩展订阅方 | 锁定目标岗位发布全量技能上下文 |
| `arena.interview.report.ready` | `arena-interview-service` | 面试报告 / Job 消费组 | 面试结束 → 报告落库 + 画像整合 + 修正岗位匹配分 |

---

## 模块八：跨语言全链路可观测性与 4C16G 生产资源治理

### 8.1 Java + Python 全链路 Tracing（Agent-Insight）
- 入口网关 `JwtAuthGlobalFilter` 统一生成/透传 `X-Trace-Id`；
- Java 侧通过 Spring AOP 切面（`QueryTraceAspect` / `LlmObservabilityAspect` / `ToolObservabilityAspect`）按**用户 Query 粒度**无侵入采集 LLM Prompt/Completion、工具耗时与状态；
- Python 侧 `services-python/common/observability.py` 在中间件中绑定 `contextvar` 并异步批量上报至 Agent-Insight（Kafka → ClickHouse），实现跨语言调用链拼接与 Token 成本统计。

### 8.2 4C16G 单机生产部署与踩坑实录
- **内存预算先行**：逐容器 `mem_limit` 封顶（Nacos 1200m / Gateway 500m / Auth 500m / Question 900m / Interview 900m / Job 512m / HKUDS/DeepTutor 1400m / Kafka 1g / ClickHouse 1g），JVM `-Xmx` 严控在容器限额的 60~70%（预留 Metaspace + 线程栈 + 堆外内存，防 cgroup OOM exit 137）；DeepTutor 复用既有 Redis DB 1 省去独立 Redis 容器开销。
- **日志防爆三道闸**：Docker `json-file` 统一 `max-size: 20m, max-file: 3`；业务日志写本地滚动文件不进 ES；ClickHouse 表级 `TTL 14 DAY`。
- **关键实测踩坑**：① Java `KafkaTemplate<String,String>` + `JsonSerializer` 会二次包壳 JSON，Python 消费端做防御性二次解码；② Next.js standalone 需 `ENV HOSTNAME=0.0.0.0` 否则容器健康检查探针拒绝连接；③ ES `bulk()` 项级失败不抛异常，必须检查 `bulkResponse.errors()` 防静默丢文档。
