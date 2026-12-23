# Interview Arena · 简历项目文案与面试亮点包

> **使用原则**：以下全部技术栈、架构决策、工程实现均 100% 对应本仓库真实代码（严禁虚构未实现功能；涉及性能/评测数据时请用自己实测环境数据替换 `[实测填写]` 占位符）。

---

## 一、三套定向简历文案（按投递岗位直接选用）

### 版本 A：Java 后端 + AI 应用复合岗（最推荐 · 含金量最高）

**Interview Arena — AI 原生求职学习闭环与模拟面试平台**  
*技术栈：Java 21、Spring Boot 3.5、Spring Cloud（Gateway / Nacos / OpenFeign / Sentinel）、Spring AI、Python（FastAPI / ARQ）、HKUDS/DeepTutor（SSO 集成）、Elasticsearch 8.11、Kafka、Redis、MySQL、Docker、Next.js 14*

- **项目简介**：面向技术求职者打造的“目标 JD 匹配 → 官方 HKUDS/DeepTutor 深度学习 → FSRS 记忆复习 → 双模式模拟面试 → 报告反哺”全链路平台，采用 **Java + Python 异构微服务架构**，在 4C16G 服务器稳定承载 10+ 容器生产运行。
- **工业级网关与第三方系统统一 SSO 集成**：基于 Spring Cloud Gateway + Nacos + Sentinel 搭建统一入口，实现**静态配置 + Redis Set 动态 IP 黑白名单**（500ms fail-open）、**JWT + Redis 白名单统一鉴权与可信头防伪造**、**路由级 QPS + 单 IP 防刷 + 异常/慢调用熔断降级**；设计 **Gateway Token Exchange SSO + JIT 多租户账号预置方案** 将开源 `HKUDS/DeepTutor`（HTTP + WebSocket）无缝收编至统一网关，利用 60s 一次性 Redis 票据原子换取 HttpOnly Cookie 并与 `access:{userId}` 绑定，实现平台登出后 DeepTutor 权限秒级吊销。
- **高可控 AI 面试 Agent 与 Harness 工程化**：摒弃纯自由 ReAct，设计「**确定性状态机 + 受控 ReAct（MAX_STEPS=5）+ Harness 五层护栏**」编排框架，支持 **JD+简历压测** 与 **简历+FSRS查漏** 双模式策略；落地 **Redis Lua 三级原子 Token 预算**、**Redis SET NX + Lua 安全释放分布式会话锁**、12 类 Prompt 注入清洗、目标漂移零成本正则拦截、循环检测、三层参考答案防泄露及熔断降级链。
- **混合 RAG 与 FSRS-5 记忆闭环**：弃用 Milvus 并将 1024 维向量与 IK 分词 BM25 收敛至统一 ES 8.11，构建「`SCAN` 语义缓存 → 查询改写 → 双路 RRF 融合 → Cross-Encoder 精排 → Lost-in-the-Middle 重排 → SSE 流式输出」检索管道；自研 **FSRS-5 遗忘曲线引擎**（乐观锁防并发）+ 三级学习行为信号 + ES ADD-only 时间线观察记忆 + **复习 Agent 变式追问会话**。
- **异构微服务事件闭环与跨语言可观测**：全栈收敛至 **Kafka KRaft 唯一消息总线**（下线 RabbitMQ），以领域事件串通 Java 核心域与 Python 招聘服务（实现面试报告异步落库、画像整合与岗位匹配分反哺）；通过 Java Spring AOP + Python `contextvar` 接入 Agent-Insight（Kafka → ClickHouse）实现全链路 Trace 与 Token 成本追踪。

---

### 版本 B：AI Agent / 大模型应用工程岗（突出 Agent + RAG + Memory + 异构集成）

**Interview Arena — 多 Agent 协同求职学习与智能面试平台**  
*技术栈：Spring AI、FastAPI、HKUDS/DeepTutor、Spring Boot 3.5、Elasticsearch 8.11（Vector + BM25）、Kafka、Redis、ClickHouse*

- **受控 ReAct 面试 Agent + Harness 五层防护**：在真实多轮面试场景下解决 LLM 不可控、死循环、答案泄露与 Token 失控痛点——代码层接管状态机、轮次熔断、分布式会话锁、目标漂移拦截（防面试官沦为知识问答器）、三层答案防泄露与 **Redis Lua 原子 Token 预算**，ReAct 仅在受限白名单工具集内执行评估与追问决策；支持对接目标 JD Skill Gap 与 FSRS 薄弱点双模式动态注入上下文。
- **三层分层记忆 + FSRS-5 + ADD-only 读时推理**：严格分离 Memory / State / Context，实现工作记忆（Redis 滑动窗口）、情景记忆（MySQL 不可变流水）、语义记忆（MySQL 画像 + ES 向量）的面试结束异步整合；复习模块结合 FSRS-5 间隔算法与 ES ADD-only 原子事实观察（时间衰减 BM25 + kNN 分组召回 + KV Cache 友好静态前缀），由大模型读时推理历史盲区攻克进度并生成变式提问。
- **Advanced RAG 与开源 DeepTutor 统一权限收编**：基于 ES 8.11 实现 BM25 + 1024 维向量 RRF 混合召回、Cross-Encoder 精排、非阻塞 `SCAN` 语义缓存与 SSE 流式问答；通过统一网关 Token Exchange SSO 与 JIT 账号隔离，将官方开源 `HKUDS/DeepTutor` 多智能体学习工作区无缝内嵌并纳入平台统一鉴权与限流治理。
- **跨语言 Agent 可观测平台接入**：自研 Java AOP + Python 中间件 Trace 埋点 SDK，按用户 Query 粒度采集 LLM 完整 Prompt/Completion、工具轨迹与耗时，经 Kafka 异步落 ClickHouse 支持端到端排障与成本核算。

---

### 版本 C：纯 Java 后端微服务岗（突出高并发架构、网关、中间件与稳定性）

**Interview Arena — Java + Python 异构微服务学习与面试平台**  
*技术栈：Java 21、Spring Boot 3.5、Spring Cloud Gateway、Nacos、Sentinel、OpenFeign、Kafka、Redis、Elasticsearch 8.11、MySQL、Docker*

- **微服务拆分与架构演进**：主导单体应用向 5 个 Maven 子模块（`common` / `gateway` / `auth` / `question` / `interview`）+ Python 招聘服务 + 内网 `HKUDS/DeepTutor` 的平滑演进，基于 Nacos 实现跨语言统一注册发现，OpenFeign + `X-Internal-Token` 规范服务间同步契约。
- **工业级网关、统一 SSO 与稳定性保障**：实现两层 IP 黑白名单（静态兜底 + Redis 动态热更新，500ms 超时 fail-open）、非阻塞 Reactive JWT + Redis 双 Token 鉴权（防内部头伪造）、针对外部系统 `HKUDS/DeepTutor` 的一次性 Redis 票据 SSO 与 HTTP/WebSocket 双路由代理（登出秒级吊销 Cookie）、Sentinel 路由级 + 单 IP 热点限流及异常/慢调用熔断降级。
- **高并发一致性与异步解耦**：通过 **Redis Lua 原子脚本**解决多实例 Token 预算并发超卖，使用 **Redis `SET NX PX` + Lua 令牌比对释放**保障面试会话串行互斥，FSRS 卡片更新采用 MySQL `version` 乐观锁条件更新；全栈统一至 Kafka KRaft（替代 RabbitMQ），通过幂等文档 ID 与多消费组广播驱动跨服务最终一致性闭环，Docker 容器沙箱隔离执行判题代码（CPU/内存/无网限制）。
- **低成本生产运维治理**：在 4C16G 单机环境下通过中间件收敛（停用 Milvus/RabbitMQ）、逐容器 `mem_limit` 与 JVM 堆配比调优、Docker `20m×3` 日志轮转与 ClickHouse 14 天 TTL，将全栈常驻内存稳定控制在 8~9 GB 以内。

---

## 二、面试高频追问「杀手锏」答法（STAR 锚点）

1. **“你们为什么不用纯 ReAct Agent 一把梭，而是自己写状态机 + Harness？”**
   - **答法**：纯 ReAct 把流程控制权交给 LLM，在面试场景会遇到三个生产级问题：① 候选人反问几句就把面试官带偏成百科全书（目标漂移）；② 模型重复调工具或死磕一道题烧干 Token；③ 工具返回的参考答案进 Prompt 后容易被诱导套出答案。所以我们按「确定性归代码、非确定性归模型」拆分，10 个步骤里 9 步代码强控（分布式锁/防注入/漂移正则/循环检测/三层防泄露/硬轮次兜底），仅评估追问走 `MAX_STEPS=5` 受控 ReAct，兼顾智能度与生产可控性。
2. **“讲讲你记忆系统里最有意思的一个设计或踩坑？”**
   - **答法（两个真实亮点任选）**：
     - **亮点 1（RRF 噪声治理）**：早期把语义、关键词、时间、全量薄弱点四路都塞进 RRF，结果与当前问题无关的薄弱点靠排名分挤掉了强相关知识。重构后严格区分 **Query-dependent（语义+关键词走 RRF）** 和 **Query-independent（薄弱点摘要+近期面试直接进画像区）**，既省 Token 又提升相关性。
     - **亮点 2（ES ADD-only + `bulk` 静默丢数踩坑）**：复习记忆抽取采用不可变追加而非覆盖，防大模型误判覆盖历史。上线首测发现 MySQL `extracted_flag=1` 但 ES 0 文档，排查定位是 `LocalDateTime` 纳秒格式被 ES mapping 拒收，而 `esClient.bulk()` 对项级失败不抛异常导致误判成功；修复为截断秒级 + 显式检查 `bulkResponse.errors()` 失败即回滚重试 + 确定性 ID `attemptId#seq` 保证幂等。
3. **“4C16G 机器怎么跑下十几个微服务 + 中间件不 OOM？”**
   - **答法**：核心是**预算治理 + 中间件收敛**。停用 Milvus 迁入 ES 8.11 省 700MB，移除 RabbitMQ 统一 Kafka 省 400MB；实测 Nacos 600m 会触发 cgroup OOM（exit 137）循环重启，据此建立「`Xmx + Metaspace + 堆外 ≈ 70%~80% mem_limit`」的预算表，配合日志 `20m×3` 轮转与 ClickHouse 14 天 TTL，整套系统稳态内存压在 8.5GB 左右。
4. **“你们网关做了哪些工业级防护？第三方系统（DeepTutor）如何接入统一权限？”**
   - **答法**：按洋葱模型六层推进：`IpAccessControlGlobalFilter(-200)` 静态+Redis 动态黑白名单（500ms fail-open）→ `DeepTutorSsoGatewayFilter(-110)` 一次性 Redis `GETDEL` 票据换 HttpOnly Cookie + 每次请求实时校验 `access:{userId}`（平台登出秒级吊销 DeepTutor 权限）→ `JwtAuthGlobalFilter(-100)` 剥离伪造内部头 + Reactive Redis 白名单校验 + TraceId 注入 → `ClientTypeGlobalFilter(-90)` 多端差异化适配 → `SentinelGatewayConfig` 路由级 QPS + 单 IP 防刷 + 异常/慢调用熔断降级（区分 429 限流与 503 熔断）→ Nginx 80 显式清空通道头防伪造、3782 转发 HTTP + WebSocket。

---

## 三、待你亲自补填的实测量化指标（面试前跑一遍即可）
- RAG 评测集实测：用 `RagEvaluator` 跑 50~100 题对比，记录你的真实数据 → *纯向量 Hit Rate@5 = `[实测]%` → 混合 RRF = `[实测]%` → 混合 + Rerank = `[实测]%`*。
- 端到端压测数据：网关 QPS 拦截验证、面试单轮 P95 延迟（`[实测]s`）、语义缓存命中响应耗时（`<100ms`）。
