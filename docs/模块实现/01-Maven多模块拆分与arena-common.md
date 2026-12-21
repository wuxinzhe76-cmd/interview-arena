# 01 - Maven 多模块拆分与 arena-common

> 微服务升级阶段一的核心：把单体 Spring Boot 后端拆成 Maven 五模块，包名不变、物理分模块。
> 本文记录拆分边界决策、optional 依赖技巧、组件扫描策略、两轮依赖下沉的原因。

---

## 职责定位

- **父工程 `backend/pom.xml`**：聚合五个子模块，统一管理 Spring Boot / Spring Cloud / Spring AI 版本（BOM import），管理 Lombok 注解处理器与 boot 打包插件。
- **arena-common**：共享库（**无启动类、不打可执行 jar**），承载数据实体/Mapper、通用工具（JWT/响应封装/异常）、以及 Agent 基础设施（Harness/LLM/工具 API/可观测/RAG 模型等）。
- **四个可执行模块**：arena-auth-service(8081)、arena-question-service(8082)、arena-interview-service(8083)、arena-gateway(8080)，各自有启动类和 Dockerfile。
- 拆分策略：**包名保持 `com.charles.interview.arena` 不变**，只做物理分模块。好处是海量 import 语句零改动，坏处是必须靠「classpath 隔离 + 扫描策略」防止 Bean 误加载（见下文）。

## 关键文件

- `backend/pom.xml`（父 POM，五模块聚合 + dependencyManagement）
- `backend/arena-common/pom.xml`（optional 依赖标记）
- `backend/arena-auth-service/pom.xml`（最轻量：只依赖 common + nacos-discovery）
- `backend/arena-question-service/pom.xml`（显式引入 AI/ES/Kafka/PDF/Flyway）
- `backend/arena-interview-service/pom.xml`（额外引入 OpenFeign/LoadBalancer/MCP）
- `backend/arena-gateway/pom.xml`（WebFlux 网关，**不依赖 arena-common**）
- `backend/arena-auth-service/src/main/java/com/charles/interview/arena/AuthApplication.java`
- `backend/arena-question-service/src/main/java/com/charles/interview/arena/QuestionApplication.java`
- `backend/arena-interview-service/src/main/java/com/charles/interview/arena/InterviewApplication.java`

## 实现要点

### 1. 版本矩阵（父 POM 实测值）

| 项 | 版本 |
|---|---|
| spring-boot-starter-parent | 3.5.15 |
| Java | 21 |
| Spring Cloud | 2025.0.0 |
| Spring Cloud Alibaba | 2023.0.3.3 |
| Spring AI（BOM） | 1.1.2 |
| spring-ai-alibaba | 1.0.0.2 |
| MyBatis-Plus | 3.5.12 |
| jjwt | 0.12.6 |
| Sentinel | 1.8.8 |

父 POM 用三个 BOM `import` 统一管版本，并把 `arena-common` 也放进 dependencyManagement，子模块引 common 不写版本号。

### 2. optional 依赖技巧（拆分成败的关键）

common 里既有 auth 需要的 JWT/MyBatis-Plus，也有只有 question/interview 需要的 AI/ES/Kafka/PDF。如果全部普通依赖，auth 会被传递引入 Spring AI 自动配置，启动就要连 DashScope/ES。解法是在 **common 中把重依赖标 `<optional>true</optional>`**：

```xml
<!-- arena-common/pom.xml：optional：仅 question/interview 服务显式引入 -->
<dependency>
    <groupId>org.springframework.kafka</groupId>
    <artifactId>spring-kafka</artifactId>
    <optional>true</optional>
</dependency>
<dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-starter-model-openai</artifactId>
    <optional>true</optional>
</dependency>
```

optional 的语义：**编译期 common 自己能用，但不向下游传递**。question/interview 的 pom 再显式声明同一批依赖（spring-kafka、data-elasticsearch、spring-ai-starter-model-openai、spring-ai-alibaba-starter-dashscope、vector-store-elasticsearch、spring-ai-rag、advisors-vector-store、pdfbox 3.0.4）。auth 的 pom 只有 common + nacos-discovery + lombok，classpath 上根本没有 AI 类，自动配置自然不触发。

### 3. 组件扫描策略（包名不变的代价）

因为所有模块共用根包 `com.charles.interview.arena`，默认的 `@SpringBootApplication` 根包扫描会把 classpath 上所有 Bean 都扫进来。三种处理：

**auth：白名单扫描。** common 是全量共享库，auth 只允许加载四个基础包：

```java
@SpringBootApplication(scanBasePackages = {
        "com.charles.interview.arena.common",
        "com.charles.interview.arena.config",
        "com.charles.interview.arena.exception",
        "com.charles.interview.arena.admin"
})
@MapperScan("com.charles.interview.arena.mapper")
@EnableDiscoveryClient
public class AuthApplication { ... }
```

不扫 `agent` 包 → LlmConfig/ObservabilityConfig 等 AI Bean 不进容器（双保险：classpath 上也没有 AI 依赖）。

**question / interview：根包扫描。** 注释里写得很清楚：「classpath 上只有 common + 本域代码，根包扫描不会误加载面试域 Bean」。物理分模块后，question 的 jar 里没有 interview 的编排器类，反之亦然，所以可以放心用默认扫描。

**gateway：完全独立。** WebFlux 技术栈与 common 里的 spring-boot-starter-web（Servlet）冲突，所以 gateway **不依赖 common**，JWT 密钥/解析逻辑在 `JwtAuthGlobalFilter` 内独立实现（与 common `JwtUtil` 口径一致）。

### 4. 两轮依赖下沉（为什么 common 越拆越"胖"）

拆分不是把 agent 包整体留给面试服务就完事，编译期依赖逼着做了两轮下沉：

- **第一轮**（基础层下沉）：`model`（entity/dto/vo/enums）、`mapper`、`agent/harness/common`（CircuitBreaker/FallbackChain/TokenBudget/HarnessConfig）、`agent/guardrail`、`agent/tool/api`（Tool/ToolExecutor/ToolRegistry 等接口层）、`agent/llm`、`agent/observability`、`agent/rag/model + event`、`agent/runtime/state`、`agent/planning/model + harness`、`agent/perception/model`、`agent/aop`（SentinelConfig）。
- **第二轮**（被题库服务倒逼）：`agent/orchestration/react`（ReActExecutor 五件套）、`agent/perception` 全部（intent/normalization/parsing/validation + PerceptionService）、`agent/memory/episodic + semantic + retrieval`、`WebSearchTool`、`SemanticCache` 也下沉 common。

第二轮的直接证据是题库服务 `QuickAskService` 的 import：它同时依赖 `ReActExecutor`、`PerceptionService`、`MultiStrategyMemoryRetriever`、`SemanticCache`——询问助手是题库域功能，但这些组件原本在面试域。与其复制代码，不如把「两个 Agent 共用的执行内核」下沉共享库，**域服务只保留各自的编排器与工具实现**（面试的 InterviewOrchestrator/PickQuestionTool 留在 interview；题库的 QuickAskService/HybridRetriever 留在 question）。

### 5. 拆分边界总览

| 模块 | 留在本模块的域代码 | 依赖 common 的部分 |
|---|---|---|
| auth | admin/UserController + UserServiceImpl | JwtUtil/JwtInterceptor/异常/User 实体/Mapper |
| question | admin 题库 CRUD、judge 判题、memory FSRS、rag 检索问答、InternalApiController | 实体/Mapper、LLM/Harness/ReAct/感知/语义缓存 |
| interview | 编排器/状态机工具/MCP/报告/记忆整合、Feign client | 同上 + runtime.state 状态存储 |
| gateway | 过滤器 + Sentinel 配置 | 不依赖（WebFlux 隔离） |

## 配置说明

- 父 POM `pluginManagement` 统一配置 maven-compiler-plugin 的 Lombok annotationProcessorPaths，boot 插件 exclude lombok（不打进 fat jar）。
- 只有四个服务模块声明 `spring-boot-maven-plugin` 执行 repackage；common 不声明 → 产出普通 jar 供依赖。
- 每个服务的 `application.yaml` 都带 `spring.config.import: optional:file:.env[.properties]`，本地开发用 .env 注入密钥，容器用环境变量覆盖。
- Nacos 注册统一 `spring.cloud.nacos.discovery.server-addr: ${NACOS_ADDR:117.72.62.12:8848}`，`register-enabled: ${NACOS_ENABLED:true}` 可一键关闭。

### 6. 模块目录速览（拆分后实际结构）

```
backend/
├── pom.xml                    # 父 POM：五模块聚合 + BOM
├── arena-common/              # 共享库（无启动类）
│   └── src/main/java/com/charles/interview/arena/
│       ├── common/            # JwtUtil/JwtInterceptor/BaseResponse/ResultUtils
│       ├── config/            # WebMvcConfigure/MybatisPlusConfig/CacheConfig
│       ├── exception/         # BusinessException/GlobalExceptionHandler/ThrowUtils
│       ├── mapper/            # 16 个 MyBatis-Plus Mapper
│       ├── model/             # entity/dto(含 dto/internal)/vo/enums
│       └── agent/             # harness/guardrail/tool.api/llm/observability/
│                              # react/perception/memory(部分)/rag(model+SemanticCache)
├── arena-auth-service/        # 8081：admin/UserController + UserServiceImpl
├── arena-question-service/    # 8082：admin/judge/agent/memory + db/migration
├── arena-interview-service/   # 8083：agent/编排/工具/MCP/client(Feign)
└── arena-gateway/             # 8080：gateway/filter + config（独立包）
```

### 7. 编译与打包

- 全量：`mvn package -DskipTests`（父 POM 聚合，common 先装 reactor）。
- 单模块带依赖：`mvn -pl arena-question-service -am package`（-am 连带构建 common）。
- 产物：四个服务的 `target/*.jar` 为可执行 fat jar；common 的 jar 仅供依赖，Dockerfile 只 COPY 服务 jar。

## 面试怎么讲

**Q1：为什么拆模块不改包名？不怕 Bean 冲突吗？**
答：改包名要动几千处 import，收益低风险高。保持包名后靠两层隔离：物理上各服务 jar 只含本域类 + common，根包扫描扫不到别域；auth 因为不需要 agent 包，用 scanBasePackages 白名单限定四个基础包。本质是「**classpath 即边界**」——编译期决定能加载什么，比运行期条件注解更干净。

**Q2：optional 依赖解决什么问题？和 provided 有什么区别？**
答：解决共享库把重依赖强塞给轻量服务的问题。common 把 AI/ES/Kafka/PDF 标 optional，auth 不传递引入，启动不触发 Spring AI 自动配置；question/interview 显式声明才拿到。provided 是「容器/运行环境会提供」（如 servlet-api），optional 是「下游要不要自己决定」，语义不同。实际开发中写 starter/共享库时 optional 是标配手法（★★★★，Spring Boot 自动配置源码里大量使用）。

**Q3：什么代码该下沉 common，什么该留在域服务？**
答：判断标准是「是否被两个以上域复用且无域状态」。执行内核（ReActExecutor、LlmInvoker、TokenBudget、工具 API）被面试和题库两个 Agent 共用 → 下沉；编排器（InterviewOrchestrator）和域工具（PickQuestionTool）绑定具体业务 → 留在域内。我们经历了两轮下沉，第二轮就是被 QuickAskService 的编译依赖倒逼的，这说明拆分边界要靠编译器验证而不是拍脑袋。

## 复习检查清单

- [ ] 能默写五模块名 + 端口 + 各自职责一句话
- [ ] 能说清 optional 的传递语义，并指出 common 中哪 8 个依赖是 optional
- [ ] 能解释 auth 为什么用 scanBasePackages 而 question/interview 用根包扫描
- [ ] 能说出 gateway 不依赖 common 的原因（WebFlux vs Servlet）
- [ ] 能复述两轮下沉的清单和第二轮的触发原因（QuickAskService 依赖）
- [ ] 记住版本矩阵：Boot 3.5.15 / Cloud 2025.0.0 / Alibaba 2023.0.3.3 / AI 1.1.2
