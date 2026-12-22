# 05 - arena-interview-service 智能面试服务

> Agent 编排核心：状态机护栏 + ReAct 面试官 + Harness 全家桶 + 报告与记忆整合 + MCP Server。
> 端口 8083，选题/检索经 Feign 调题库服务，不再直连题库域 Service/Mapper。

---

## 职责定位

- 面试会话生命周期：start → answer（循环）→ end → report 查询 & history 历史列表（5 接口）。
- **双模式策略扩展（`InterviewContextStrategy`）**：支持模式 1（指定题库）、模式 2（大厂随机）、模式 3（JD+简历实战压测，对接 `arena-job-service` 计算 Skill Gap）、模式 4（简历+题库/FSRS 融合查漏，对接 `arena-question-service` 逾期队列）。
- **代码管确定性、模型管决策**：分布式会话锁（`DistributedSessionLock` Redis SET NX + Lua）、Redis Lua `TokenBudget`、轮次/记忆落库/护栏由代码强制执行，评估/追问/换题由 ReAct 循环自主决策。
- 面试结束发 Kafka 报告事件，消费侧做记忆整合（工作→情景→语义）+ 结构化评估报告落库（`V10 interview_report`）并更新 `interview_session.status = 2`。
- 对外暴露 MCP Server（SSE），让 Claude Desktop / Cursor 等外部 Agent 调用面试数据工具。

## 关键文件

- `backend/arena-interview-service/src/main/java/com/charles/interview/arena/InterviewApplication.java`
- `.../agent/controller/InterviewController.java`
- `.../agent/orchestration/interviewer/InterviewOrchestrator.java`、`InterviewServiceImpl.java`、`InterviewLlmService.java`
- `.../agent/orchestration/harness/ThreeLayerController.java`
- `.../agent/tool/impl/PickQuestionTool.java`、`GetQuestionDetailTool.java`、`RetrieveKnowledgeTool.java`、`GetWeakPointsTool.java`、`RetrieveMemoryTool.java`
- `.../agent/client/QuestionServiceClient.java`、`FeignInternalConfig.java`
- `.../agent/mcp/McpInterviewTools.java`
- `.../agent/memory/MemoryFacade.java`、`consolidation/ProfileUpdateService.java`、`working/WorkingMemoryService.java`
- `.../agent/orchestration/interviewer/KafkaReportProducer.java`、`KafkaReportConsumer.java`、`InterviewKafkaConfig.java`、`PdfReportService.java`
- `.../agent/reflection/ReflectionService.java` + harness（OutputValidator/RepairRetryHandler/ReflectionLimitPolicy/CorrectionPromptBuilder）
- common 侧：`agent/runtime/state/InterviewStage.java`、`AgentStateStore.java`；`agent/orchestration/react/ReActExecutor.java`；`agent/harness/common/*`、`agent/guardrail/*`、`agent/planning/harness/*`

## 实现要点

### 1. 状态机（common InterviewStage）

```java
public enum InterviewStage {
    CREATED,        // 已创建,未开始
    QUESTIONING,    // 提问中
    EVALUATING,     // 评估回答中
    ENDING,         // 正在结束
    ENDED           // 已结束
}
```

状态存 Redis（AgentStateStore / InterviewAgentState，TTL `interview.redis-ttl: 2h`）。并发防护：InterviewOrchestrator 内 `ConcurrentHashMap<Long, ReentrantLock> sessionLocks`，**同一会话的回答提交/结束串行化**，防 check-then-act 竞态。

### 2. 编排分工（InterviewOrchestrator 类注释原文归纳）

代码侧（模型无权跳过）：Harness 护栏（InputSanitizer/GoalDriftDetector/LoopDetector/OutputMonitor）、每轮记忆落库 `MemoryFacade.rememberTurn`、轮次递增、ThreeLayerController 对模型指令最终裁决（追问超限强制换题/总轮次强制结束）、结束副作用（发报告 MQ + 清理短期记忆）。
模型侧（ReActExecutor）：面试官 persona + 工具白名单，自主决定查详情→评估→追问/换题/结束，`final_answer = {reply_to_user, action_directive, current_topic_mastery}`。
开场白等确定性话术走 InterviewLlmService 单次生成，不进循环。

面试官工具白名单：

```java
private static final List<String> INTERVIEWER_TOOLS =
        List.of("getQuestionDetail", "pickQuestion", "getWeakPoints");
```

### 3. Harness 组件清单

| 组件 | 所在模块/包 | 作用 |
|---|---|---|
| InputSanitizer / SecurityGuard | common guardrail.input | 输入清洗、注入检测 |
| OutputMonitor | common guardrail.output | 输出监控（泄露/违规） |
| ToolPermission | common guardrail.tool | 工具权限分级（READ 等） |
| CircuitBreaker / FallbackChain / TokenBudget / HarnessConfig | common harness.common | 熔断、降级链、三级 Token 预算（global 100000/session 20000/round 15000） |
| LoopDetector / GoalDriftDetector / PlanningConstraints / PlanningRecovery / StructuredErrorHandler | common planning.harness | 死循环检测、目标漂移、规划约束与恢复 |
| ToolErrorClassifier / ToolResultSanitizer | common tool.harness | 工具错误分类、结果消毒 |
| ThreeLayerController | interview orchestration.harness | 模型指令三层裁决 |
| OutputValidator / RepairRetryHandler / ReflectionLimitPolicy / CorrectionPromptBuilder | interview reflection.harness | 反思校验、修复重试、反思限次 |

ReActExecutor（common）：`MAX_STEPS = 5` 硬上限、Observation 截断 2000 字符、重复调用检测、最后一步强制 final_answer、sessionId/userId 由代码注入 ToolInput（模型无法伪造身份）、每轮开始 `tokenBudget.resetRound(sessionKey)`。

### 4. Feign 调用点（四个改造后的工具）

- **PickQuestionTool**：`questionServiceClient.pickQuestion(new QuestionPickRequest(...))`。isFirst=true 走记忆驱动（`memoryFacade.retrievePersistentWeakPoints` 取最差薄弱点 topic 出题，失败降级随机）；抽题成功统一更新工作记忆（setCurrentQuestion/resetQuestionRound/addUsedQuestion）；**返回前 `withoutAnswer` 抹掉参考答案**——ReAct 会把工具结果回灌 Prompt，防答案泄露。
- **GetQuestionDetailTool**：Feign 取完整题（含答案，评估阶段用），`@Cacheable(value="question:detail", key="#input.params['questionId']")` Redis 缓存 30m + `@CacheEvict` 失效入口。
- **RetrieveKnowledgeTool**：Feign `/retrieval/hybrid`，TOP_K=5，检索链路整体在题库服务。
- **McpInterviewTools**：getQuestionDetail/listQuestions 也改走 Feign（getInterviewHistory/getSessionInfo 属本域仍直查 Mapper）。

### 5. 报告与记忆整合（Kafka 闭环）

结束时 KafkaReportProducer `@Async` 发 `{sessionId,userId,timestamp}` 到 `arena.interview.report.ready`（3s 超时降级，不阻塞 HTTP）。KafkaReportConsumer（group arena-interview-report）：① `memoryFacade.consolidate(sessionId, userId)` 工作→情景→语义记忆升级、更新用户画像；② `pdfReportService.generateReportPdf(sessionId)`（PDFBox）。Python job/tutor 服务也订阅同 topic 做匹配分反哺/补弱清单（文档 06/08/09）。

### 6. MCP Server

pom 引 `spring-ai-starter-mcp-server-webmvc` + `spring-ai-starter-mcp-client`。McpInterviewTools 用 Spring AI `@Tool/@ToolParam` 注解暴露 4 个工具：getInterviewHistory / getSessionInfo / getQuestionDetail / listQuestions。外部客户端连 `http://host:8080/sse` 即可把面试平台当知识源。

## 配置说明

- 面试参数：`interview.max-rounds: 10`、`max-question-rounds: 3`（单题追问上限）、`history-window-size: 10`、`redis-ttl: 2h`。
- Feign：`spring.cloud.openfeign.client.config.arena-question-service.connect-timeout: 5000 / read-timeout: 30000`。
- MCP：server name interview-arena-server / version 1.0.0 / SYNC / SSE / sse-endpoint `/sse`；client `enabled: ${MCP_CLIENT_ENABLED:false}`（容器显式关）。
- 向量库 `initialize-schema: false`（索引由题库服务创建，本服务只读）。
- 启动类 `@EnableFeignClients(basePackages = "com.charles.interview.arena.agent.client")`。
- 容器 900m，JVM `-Xms384m -Xmx640m -XX:MaxMetaspaceSize=192m`。

### 7. 开始面试源码流程（InterviewOrchestrator.startInterview）

```java
// 1. 创建面试会话
InterviewSession session = new InterviewSession();
session.setUserId(userId);
session.setMode(dto.getMode());
session.setBankId(dto.getBankId());
session.setStatus(0);
sessionMapper.insert(session);

// 2. 抽第一道题（记忆驱动出题；工具内部完成 setCurrentQuestion/addUsedQuestion）
ToolResult pickResult = toolExecutor.execute("pickQuestion",
        ToolInput.builder().sessionId(sessionId).userId(userId).build()
                .with("mode", dto.getMode())
                .with("bankId", dto.getBankId())
                .with("isFirst", true));

// 3. 生成开场提问（确定性单次生成，不走 ReAct）
AiInterviewResponseDTO aiResp = interviewLlmService.generateOpening(firstQuestion);

// 4. 记住这一轮（情景记忆落库 + 工作记忆对话历史，一次写入）
memoryFacade.rememberTurn(sessionId, firstQuestion.getId(), "assistant", openingQuestion, 0);
```

### 8. 三接口与身份获取（InterviewController）

```java
@PostMapping("/start")   // InterviewStartDTO(mode, bankId) → InterviewStartVO
@PostMapping("/answer")  // InterviewAnswerDTO(sessionId, answer) → InterviewAnswerVO
@PostMapping("/end/{sessionId}")  // → Boolean
```

三个接口统一 `Long userId = (Long) request.getAttribute("userId")`（JwtInterceptor 注入），为空抛 NOT_LOGIN_ERROR。开始面试是确定性流程不进入 ReAct；answer 才走「护栏 → ReAct 决策 → ThreeLayerController 裁决 → 记忆落库」全链路。

## 面试怎么讲

**Q1：为什么不让 LLM 全权编排面试？**
答：LLM 决策不可靠且不可审计。我们把「不能出错的事」交给代码：轮次上限、每轮记忆落库、护栏检测、结束副作用；把「需要智能的事」交给 ReAct：评估回答质量、决定追问还是换题。ThreeLayerController 是最后一道闸——模型说继续追问但轮次超限，代码强制换题。这就是 Harness 工程：**模型的自由度被确定性框架包裹**。

**Q2：PickQuestionTool 为什么要抹掉参考答案？**
答：ReAct 的 Observation 会拼进下一轮 Prompt。选题阶段不需要答案，带上它就有被模型复述给候选人的泄露风险。所以选题工具返回 withoutAnswer 副本，评估阶段需要答案时由 getQuestionDetail 单独提供并配合 OutputMonitor 泄露检测——**按阶段最小化敏感数据暴露**。

**Q3：同一会话并发提交怎么防？**
答：会话级 ReentrantLock（ConcurrentHashMap 按 sessionId 取锁），answer/end 串行执行，防止两个请求同时读到旧轮次各自 +1 的 check-then-act 竞态。单机 MVP 用 JVM 锁足够；多实例部署要换成 Redis 分布式锁，这是已知的扩展点。

## 复习检查清单

- [ ] 能画出五状态状态机与三接口
- [ ] 能背「代码管什么 / 模型管什么」分工清单
- [ ] 记住面试官白名单三工具与 ReAct MAX_STEPS=5、Observation 2000
- [ ] 能讲四个 Feign 改造点及 withoutAnswer 的防泄露动机
- [ ] 能说出报告事件的生产（@Async 3s 降级）与消费（consolidate + PDF）
- [ ] 知道 MCP Server 的 4 个工具与 /sse 端点、client 默认关闭
