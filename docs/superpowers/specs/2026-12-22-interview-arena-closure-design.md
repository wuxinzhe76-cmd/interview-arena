# Interview Arena 方案 A 全栈闭环设计与工程收口规范

> 日期：2026-12-22  
> 状态：已确认（方案 A：生产完整闭环版，不新建独立小程序/音视频工程；清理全部旧个人笔记与过时文档）

## 1. 目标与边界

### 核心目标
打通「以找工作为目的的学习闭环」在 **工业级网关、分布式 Harness、双模式模拟面试、复习 Agent 连续会话、Web 前端承接** 五个维度的最后两公里，使整套 Java + Python 异构微服务在代码、测试与前端演示上完全闭环，并交付面向深度学习的模块手册与简历文案。

### 明确的非目标
- 不新建 UniApp / 微信小程序 / Flutter 客户端工程（网关 `X-Client-Type` 协议层已就绪）；
- 不引入需要外部 RTC / ASR 服务的语音与视频面试；
- 不新增额外重中间件（严格维持 4C16G 下的 MySQL + Redis + ES 8.11 + Kafka + Nacos 约束）。

## 2. 架构与模块设计

### 2.1 工业级网关层（`arena-gateway`）
1. **IP 黑白名单过滤器 `IpAccessControlGlobalFilter`（Order = -200，最高优先级）**
   - 真实 IP 提取：优先取 `X-Forwarded-For` 首段 → `X-Real-IP` → `RemoteAddress`。
   - Redis 动态集合：`gateway:ip:whitelist`（Set）命中直接跳过限流/风控并打标 `X-Gateway-Whitelisted: true`；`gateway:ip:blacklist`（Set）命中直接返回 HTTP 403 + `{"code":40301,"data":null,"message":"访问受限，请联系管理员"}`。
   - 静态配置兜底：`gateway.access.blacklist` / `gateway.access.whitelist`，Redis 异常时 fail-open 降级为静态名单不拖垮网关。
2. **Sentinel 分级限流 + 熔断降级（`SentinelGatewayConfig`）**
   - 保留 5 条路由级 QPS 规则（interview 5 / tutor 3 / job 5 / auth 10 / question 50）；
   - 新增基于客户端 IP（`X-Forwarded-For` / 远端地址）的参数限流保护（单 IP 高频防刷）与下游慢调用/异常比例熔断降级规则（`DegradeRule`），降级返回统一 JSON（`code=42900 / 50300`）而非裸 500。
   - 暴露 `reloadRules()` 支持热更新。
3. **多端差异化适配（`ClientTypeGlobalFilter`，Order = -90）**
   - 归一化 `X-Client-Type`（`web` / `app` / `wechat_mp`）；
   - 按端注入默认分页头 `X-Client-Page-Size`（web=20, app=10, wechat_mp=10）和响应精简标识 `X-Client-Compact`（web=false, 移动端=true），供下游服务无侵入适配。

### 2.2 分布式 Harness 与存量修复（`arena-common`）
1. **`TokenBudget` Redis Lua 原子化 + 内存降级**
   - 构造器兼容无 Redis（纯单测/无 Redis 场景）与注入 `StringRedisTemplate`（生产分布式场景）。
   - Redis 路径使用 Lua 脚本一次性原子完成「日全局预算 + 会话预算 + 轮次预算」检查与扣减，避免多实例并发超卖；Redis 故障自动降级本地原子计数器。
2. **`LlmConfig` 修复 `fallbackChatClient`**
   - 为 `fallbackChatClient` 显式绑定 `OpenAiChatOptions.builder().model(fallbackModel).temperature(fallbackTemp).build()`，确保真正切到降级模型。
3. **`SemanticCache` 去 `KEYS` 扫描**
   - 用 `redisTemplate.scan(ScanOptions.scanOptions().match(CACHE_PREFIX + "*").count(100).build())` 替代阻塞式 `keys()`，限制最大扫描条目 500，且用单次 embedding 传参避免 `get/put` 重复向量化。

### 2.3 双模式面试 + 分布式会话锁 + 报告持久化（`arena-interview-service`）
1. **数据表迁移 `V10__create_interview_report.sql`**
   - `interview_report`：`id`, `session_id` (unique), `user_id`, `mode`, `overall_score`, `summary`, `strengths_json`, `weaknesses_json`, `suggestions_json`, `learning_path_json`, `markdown_content`, `create_time`, `update_time`。
2. **跨服务客户端扩展**
   - `arena-question-service` `InternalApiController` 新增 `GET /api/internal/memory/overdue/{userId}`（查询 `user_memory_card` 到期题目列表）。
   - `arena-interview-service` 新增 `JobServiceClient`（Feign/RestClient 调 `arena-job-service` `GET /api/job/internal/target/{userId}`，失败优雅降级返回 null）。
3. **双模式策略 `InterviewContextStrategy`**
   - 兼容现有 `mode=1`（指定题库）、`mode=2`（大厂随机）；
   - 新增 **`mode=3`（JD + 简历实战压测）**：拉取目标 JD 技能树 + 简历技能/项目，计算 Skill Gap（按 weight 降序），构造 `InterviewContext`（含目标岗位、Gap 技能清单、简历项目深挖线索），优先按 Gap 主题抽题并注入系统提示词；
   - 新增 **`mode=4`（简历 + 题库/FSRS 融合查漏）**：按「顽固薄弱点 > FSRS 逾期未复习题 > 简历技术栈高频题」三级优先级抽题，并把薄弱点上下文注入面试官 Prompt。
4. **会话锁分布式化**
   - 新增 `DistributedSessionLock`：优先使用 Redis `SET key token NX PX 15000` + Lua 比对 token 释放锁；未注入 Redis 时回退 `ReentrantLock`。
5. **报告落库与查询闭环**
   - `PdfReportService` 生成结构化报告（含总分/优势/不足/建议/学习路径/Markdown 全文）并 `upsert` 到 `interview_report` 表，同步更新 `interview_session.status = 2` 及 `score`；
   - `InterviewController` 新增 `GET /api/interview/report/{sessionId}` 与 `GET /api/interview/history`。

### 2.4 复习 Agent 连续会话（`arena-question-service`）
- 新增 `ReviewSessionService` + Redis 会话态 `mem:review:session:{sessionId}`（TTL 2h）：
  - `POST /api/memory/review/session/start`：按「逾期 > 新学 > 薄弱」加载今日待复习题队列（默认最多 10 题），调用 `ReviewPromptAssembler` + `MemoryObservationRetriever` + `ChatClient` 生成**变式提问**（避免死记硬背原题干，LLM 失败优雅降级为原题干）。
  - `POST /api/memory/review/session/answer`：调用 `AnswerScoreService` 客观评分 → `MemoryCardService.recordAnswerReview` 更新 FSRS 曲线与流水 → 发 Kafka 抽取事件 → 返回本轮评分/命中要点/缺口 + 下一题变式题干（若完成队列则返回整场复习总结）。
  - `GET /api/memory/review/session/{sessionId}`：查询会话当前进度与已完成题数。

### 2.5 Web 前端全闭环（`frontend/`）
- 保持暖米白（cream / ink / accent）视觉体系、零重图表库、沿用 `lib/request.ts`（json-bigint + 自动带 token）。
- 新增页面与能力：
  1. `/jobs`：岗位列表/检索、录入 JD、提交合规采集 URL、粘贴简历解析、单岗/推荐匹配与 Skill Gap 展示、一键锁定目标岗位、一键发起 **JD+简历模拟面试**。
  2. `/tutor`：目标岗位 Gap 分析与报告展示、定制学习路径（进度 + 条目列表）、**LangGraph 互动精讲 & 测验补弱循环**、知识图谱节点/依赖边可视化、**DeepTutor RAG + SSE 流式答疑**。
  3. `/interview`：4 种模式选择（突出 JD+简历压测、简历+FSRS查漏）、历史面试侧栏/抽屉、面试结束后自动轮询展示结构化评估报告（总分/优势/不足/学习建议/Markdown 全文），移除遗留调试条。
  4. `/review`：在今日队列顶部增加「开始今日复习（AI 变式追问）」沉浸式连续复习视图，串起整轮到期复习。

### 2.6 文档治理与交付件
- 删除所有过时单体文档与个人旧笔记（`docs/qa/`、`docs/八股映射表.md`、`docs/面试亮点.md`、`docs/面试问题/`、`docs/实现笔记/`、`docs/HARNESS_ENGINEERING.md`、`docs/RAG_*.md`、`.agent/`、`tasks/`、`项目出现的问题.md`、`backend/HELP.md`、`backend/README.md`）。
- 保留并更新 `docs/架构文档/` 与 `docs/模块实现/` 作为权威工程文档。
- 新增两大核心交付文档：
  1. `docs/学习手册/Interview-Arena-全模块深度学习手册.md`（按网关/认证/题库与RAG/面试Agent与Harness/记忆与FSRS/Python双服务与LangGraph/Kafka与分布式治理/可观测与部署 8 大专题，每章均含：工业级通用架构原理 + 本项目真实源码拆解 + 生产踩坑与面试深挖题）。
  2. `docs/简历与面试/Interview-Arena-简历文案与STAR亮点.md`（3 套岗位定向简历模板 + 量化指标口径说明 + 高频面试追问逐字参考答法）。
