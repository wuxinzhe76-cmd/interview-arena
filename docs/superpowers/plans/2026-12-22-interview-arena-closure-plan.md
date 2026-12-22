# Interview Arena 方案 A 全栈闭环实施计划

> **For agentic workers:** Executing natively task-by-task with TDD/unit tests and full build verification (`mvn test` + `npm run build` + `py_compile`).

**Goal:** 完成 Interview Arena 方案 A 全部剩余代码工作（工业级网关、分布式 Harness、双模式面试与报告、复习 Agent 会话、Web 前端全闭环），清理过时旧文档，并交付模块级深度学习手册与简历文案。

**Architecture:** 在现有 Maven 5 模块 + Python 2 服务 + Next.js 14 架构上增量闭环，所有分布式能力（Redis Lua 预算/分布式锁/IP 黑白名单）均支持无 Redis 降级以便单测独立运行。

**Tech Stack:** Java 21, Spring Boot 3.5.15, Spring Cloud Gateway, Sentinel, Nacos, OpenFeign, Spring AI 1.1.2, Kafka, Redis Lua, Next.js 14, TypeScript, Tailwind CSS, FastAPI, LangGraph.

**Spec:** `docs/superpowers/specs/2026-12-22-interview-arena-closure-design.md`

## Global Constraints
- 严禁引入 RabbitMQ 或 Milvus；消息总线唯一为 Kafka，向量/倒排统一为 ES 8.11。
- 所有 Java 新增逻辑必须有对应 JUnit 5 单元测试且 `mvn test` 全绿。
- 前端严格 TypeScript 校验，`npm run build` 必须 exit 0。
- 已有对外接口路径保持向后兼容（`mode=1/2` 面试、旧复习接口等不得破坏）。

## Review Focus
- 网关 IP 黑白名单在 Redis 不可用时不能阻塞或 500，必须降级静态名单放行正常请求。
- `TokenBudget` 在跨天边界与多会话并发扣减时不能漏重置或跨会话串账。
- 模式 3/4 面试在 `arena-job-service` 未设置目标岗位或服务不可用时，必须优雅降级随机/薄弱点出题而不是 500。
- 面试报告查询接口必须校验归属权（只能查自己的 sessionId），防越权读取他人面试报告。
- 复习 Agent 会话在今日无到期题时返回清晰空态；LLM 变式生成超时/异常时降级展示原题干不中断复习。

---

### Task 1: 工业级网关增强（arena-gateway）
- Create: `backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/filter/IpAccessControlGlobalFilter.java`
- Modify: `backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/config/SentinelGatewayConfig.java`
- Modify: `backend/arena-gateway/src/main/java/com/charles/interview/arena/gateway/filter/ClientTypeGlobalFilter.java`
- Modify: `backend/arena-gateway/src/main/resources/application.yaml`
- Test: `backend/arena-gateway/src/test/java/com/charles/interview/arena/gateway/filter/IpAccessControlGlobalFilterTest.java`, `ClientTypeGlobalFilterTest.java`

### Task 2: 分布式 TokenBudget + LlmConfig + SemanticCache 修复（arena-common）
- Modify: `backend/arena-common/src/main/java/com/charles/interview/arena/agent/harness/common/TokenBudget.java`
- Modify: `backend/arena-common/src/main/java/com/charles/interview/arena/agent/harness/common/HarnessConfig.java`
- Modify: `backend/arena-common/src/main/java/com/charles/interview/arena/agent/llm/config/LlmConfig.java`
- Modify: `backend/arena-common/src/main/java/com/charles/interview/arena/agent/rag/service/SemanticCache.java`
- Test: `backend/arena-common/src/test/java/com/charles/interview/arena/agent/harness/common/TokenBudgetTest.java`

### Task 3: 双模式面试策略 + 分布式会话锁 + 报告落库查询（arena-interview-service & arena-question-service）
- Create: `backend/arena-question-service/src/main/resources/db/migration/V10__create_interview_report.sql`
- Create: `backend/arena-common/src/main/java/com/charles/interview/arena/model/entity/InterviewReport.java`
- Create: `backend/arena-common/src/main/java/com/charles/interview/arena/mapper/InterviewReportMapper.java`
- Create: `backend/arena-common/src/main/java/com/charles/interview/arena/model/vo/InterviewReportVO.java`, `InterviewSessionVO.java`
- Create: `backend/arena-common/src/main/java/com/charles/interview/arena/model/dto/internal/OverdueQuestionItem.java`
- Modify: `backend/arena-question-service/src/main/java/com/charles/interview/arena/admin/controller/InternalApiController.java`
- Modify: `backend/arena-interview-service/src/main/java/com/charles/interview/arena/agent/client/QuestionServiceClient.java`
- Create: `backend/arena-interview-service/src/main/java/com/charles/interview/arena/agent/client/JobServiceClient.java`
- Create: `backend/arena-interview-service/src/main/java/com/charles/interview/arena/agent/orchestration/interviewer/strategy/InterviewContext.java`, `InterviewContextStrategy.java`, `JdResumeInterviewStrategy.java`, `ResumeBankInterviewStrategy.java`
- Create: `backend/arena-interview-service/src/main/java/com/charles/interview/arena/agent/orchestration/interviewer/DistributedSessionLock.java`
- Modify: `InterviewOrchestrator.java`, `InterviewService.java`, `InterviewServiceImpl.java`, `InterviewController.java`, `PdfReportService.java`, `KafkaReportConsumer.java`, `InterviewModeEnum.java`
- Test: `InterviewStrategyTest.java`, `DistributedSessionLockTest.java`

### Task 4: 复习 Agent 连续会话流水线（arena-question-service）
- Create: `backend/arena-question-service/src/main/java/com/charles/interview/arena/memory/service/ReviewSessionService.java`
- Modify: `backend/arena-question-service/src/main/java/com/charles/interview/arena/memory/model/MemoryDtos.java`
- Modify: `backend/arena-question-service/src/main/java/com/charles/interview/arena/memory/controller/MemoryController.java`
- Test: `backend/arena-question-service/src/test/java/com/charles/interview/arena/memory/service/ReviewSessionServiceTest.java`

### Task 5: Web 前端全闭环（Next.js 14）
- Modify: `frontend/src/types/index.ts`, `frontend/src/lib/api.ts`, `frontend/src/components/layout/Navbar.tsx`
- Create: `frontend/src/app/jobs/page.tsx`, `frontend/src/app/tutor/page.tsx`
- Modify: `frontend/src/app/interview/page.tsx`, `frontend/src/app/review/page.tsx`

### Task 6: 全栈验证（Maven + Next.js + Python）
- Run: `cd backend && mvn test`
- Run: `cd frontend && npm run build`
- Run: `python3 -m py_compile` on all `services-python` `.py` files

### Task 7: 清理过时文档 + 产出深度学习手册 & 简历文案
- Delete: 过时个人笔记与旧单体蓝图文档
- Create: `docs/学习手册/Interview-Arena-全模块深度学习手册.md`
- Create: `docs/简历与面试/Interview-Arena-简历文案与STAR亮点.md`
