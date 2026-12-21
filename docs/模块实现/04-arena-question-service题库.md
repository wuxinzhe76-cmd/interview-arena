# 04 - arena-question-service 题库与资产服务

> 「智能平台」定位：题库 CRUD + RAG 检索问答 + 沙箱判题 + FSRS 复习记忆，四大子域一个服务。
> 端口 8082，拥有 Flyway 迁移权与 ES question / interview_arena_vector 索引写入权。

---

## 职责定位

- **题目数据的唯一属主**：question / question_bank / test_case / submission 等表的业务写入只发生在本服务；面试服务经 Feign 内部接口访问（文档 07）。
- **RAG 能力中心**：混合检索（向量+BM25+RRF）、Cross-Encoder 精排、语义缓存、询问助手（Quick Ask ReAct Agent）。
- **判题**：Kafka 异步判题 + Docker 代码沙箱。
- **复习记忆**：FSRS 间隔重复、记忆卡、旁路 LLM 记忆抽取、学习闭环消费（TutorLearnedConsumer）。
- **schema 属主**：全库 Flyway V1~V9 由本服务独占执行，其他服务只读写数据不管迁移。

## 关键文件

- `backend/arena-question-service/src/main/java/com/charles/interview/arena/QuestionApplication.java`
- `.../admin/controller/QuestionController.java`、`QuestionBankController.java`、`TestCaseController.java`、`RagAdminController.java`、`HealthController.java`
- `.../admin/controller/InternalApiController.java`（服务间内部接口）
- `.../agent/controller/AskController.java`（/api/rag）
- `.../agent/orchestration/ask/QuickAskService.java`、`AgenticRagService.java`
- `.../agent/rag/service/HybridRetriever.java`、`BM25Retriever.java`、`RerankService.java`、`QueryRewriteTransformer.java`、`LostInTheMiddleRearranger.java`、`DocumentDeduplicator.java`、`QuestionSearchService.java`、`PdfImportService.java`、`RagService.java`、`RagEvaluator.java`、`RagGapDetectionService.java`、`UserKnowledgeBaseService.java`
- `.../judge/mq/JudgeProducer.java`、`JudgeConsumer.java`、`JudgeMqConfig.java`；`.../judge/codesandbox/DockerCodeSandbox.java`、`impl/MockCodeSandbox.java`
- `.../memory/service/MemoryCardService.java`、`AnswerScoreService.java`；`.../memory/fsrs/FsrsCalculator.java`；`.../memory/mq/MemoryExtractConsumer.java`、`TutorLearnedConsumer.java`
- `backend/arena-question-service/src/main/resources/db/migration/V1__create_user_table.sql` ~ `V9__create_memory_review_tables.sql`
- `backend/arena-question-service/src/main/resources/application.yaml`

## 实现要点

### 1. 域范围与包结构

四个顶层包对应四个子域：`admin`（题库 CRUD）、`judge`（判题+沙箱）、`agent`（RAG/问答）、`memory`（FSRS 复习）。启动类根包扫描——classpath 上只有 common + 本题库域代码，不会误加载面试域 Bean。`@MapperScan("com.charles.interview.arena.mapper")` 扫 common 里的全部 Mapper（共享数据层）。

### 2. RAG 检索链路（HybridRetriever 实测参数）

```java
private static final int VECTOR_TOP_K = 20;
private static final int BM25_TOP_K = 20;
private static final int FINAL_TOP_K = 10;
private static final double SIMILARITY_THRESHOLD = 0.5;
private static final int RRF_K = 60;
```

流程：向量 Top-20（Spring AI VectorStore → ES `interview_arena_vector`，支持 filterExpression 元数据过滤）+ BM25 Top-20（ES `question` 倒排索引，IK 分词）→ **RRF 排名融合** `score(d)=Σ 1/(60+rank)` → 去重 Top-10 → RerankService（DashScope gte-rerank API，Cross-Encoder）精排 Top-K。向量库挂了 catch 后降级纯 BM25，问答不阻断。配套组件：QueryRewriteTransformer（查询改写）、LostInTheMiddleRearranger（重排缓解长上下文中部遗忘）、DocumentDeduplicator（去重）。

### 3. 问答入口（AskController，/api/rag）

| 接口 | 说明 |
|---|---|
| POST /chat | AgenticRagService 检索问答 |
| POST /chat/stream | SSE 流式（TEXT_EVENT_STREAM_VALUE，Nginx 单独关缓冲） |
| GET /suggest | 搜索建议（公开白名单） |
| POST /quick-ask | QuickAskService：感知管线 → 语义缓存 → ReAct 循环 |
| POST /save-to-kb | 存入个人知识库 |

QuickAskService 是题库域的 ReAct Agent，工具白名单 `retrieveKnowledge / retrieveMemory / webSearch`（与面试官白名单隔离）。主链路失败降级为「确定性检索 + 单次生成」。语义缓存（common SemanticCache）：Redis 线性扫描缓存向量，cosine ≥ 0.95 命中，TTL 1h，**用过用户记忆的个性化答案不进全局缓存**。

### 4. InternalApiController（/api/internal，服务间契约）

鉴权：JwtInterceptor 白名单放行 `/api/internal`，本控制器统一 `checkToken` 校验 `X-Internal-Token`（`${INTERNAL_TOKEN:arena-internal-2026}`）。五个端点：

- `GET /question/{id}`：题目详情含参考答案。
- `POST /question/pick`：**抽题 SQL 从面试服务 PickQuestionTool 下沉至此**。三级策略：topic 模糊匹配（`like(Question::getTitle, topic).last("ORDER BY RAND() LIMIT 1")`，记忆驱动薄弱点出题）→ mode=1 指定题库（排除 excludeIds）→ 全库随机。
- `GET /question/list`：keyword 可选，limit 上限钳制 100。
- `POST /retrieval/hybrid`：HybridRetriever + RerankService，返回 `RetrievalItem(questionId,title,content,answer,tags,score)`。
- `GET /mastery/{userId}`：user_question_mastery 映射 MasteryItem，状态→分数：mastered=1.0 / learning=0.5 / weak=0.2 / 其他=0.3（DeepTutor Gap 分析数据源）。

### 5. 判题子域（Kafka 异步）

JudgeController 收提交 → JudgeProducer 发 submissionId 字符串到 `arena.judge.submit`（3 分区）→ JudgeConsumer `@RetryableTopic` 阶梯重试消费 → JudgeService.doJudge → CodeSandbox（DockerCodeSandbox 真实执行 / MockCodeSandbox 降级）。细节见文档 06。

### 6. FSRS 复习记忆子域

MemoryCardService 三级行为信号：**浏览心跳（弱）**只累计停留秒数标记候选；**点击已背诵（中）**立即建卡但「首次验证复习强制排在 1 天内」（声明与验证分离，`reviewCard(..., LocalDateTime.now().plusDays(1))`）；**提交答案（强）**LLM 评分→FSRS 更新→写流水→发 `arena.memory.extract` 异步抽取。FSRS 更新走 version 乐观锁条件 UPDATE，冲突重读重试最多 3 次。TutorLearnedConsumer 消费 Python 学习闭环事件自动建卡（文档 06）。

### 7. Flyway 归属（为什么放题库服务）

V1 user → V2 题库 → V3 判题 → V4 算法题初始化 → V5 面试表 → V6 记忆表 → V7 掌握度 → V8 review_count → V9 复习流水。**全库迁移只由一个服务执行**，避免多服务并发跑 Flyway 抢锁/版本错乱；auth/interview 虽是表的属主之一，但 pom 不引 Flyway。`baseline-on-migrate: true, baseline-version: 0` 兼容已有数据的旧库。

## 配置说明

- ES：`spring.elasticsearch.uris: http://${ES_HOST}:9200`；向量库 `interview_arena_vector`，1024 维 cosine，**`initialize-schema: true`（索引由题库服务统一创建，面试服务侧为 false 只读）**。
- LLM：OpenAI 兼容模式连 DashScope（qwen-plus，temperature 0.7），embedding 走 dashscope text-embedding-v3；`interview.llm.fallback` qwen-turbo / budget global 100000 / session 20000 / round 15000（与面试服务共用 LlmInvoker 口径）。
- Kafka：JsonSerializer/JsonDeserializer，group `arena-question`，`spring.json.trusted.packages: "*"`。
- Redis 缓存：`spring.cache` cache-names `question:detail`，TTL 30m。
- 可观测：`observability.service-name: arena-question-service`，默认 enabled=false。
- 容器 900m，JVM `-Xms384m -Xmx640m -XX:MaxMetaspaceSize=192m`。

### 8. 抽题三级策略源码（InternalApiController.pickQuestion）

```java
// 1. topic 优先：按薄弱点主题模糊匹配
if (request.topic() != null && !request.topic().isBlank()) {
    LambdaQueryWrapper<Question> wrapper = new LambdaQueryWrapper<Question>()
            .like(Question::getTitle, request.topic())
            .last("ORDER BY RAND() LIMIT 1");
    Question q = questionService.getOne(wrapper);
    if (q != null) return ResultUtils.success(q);
}
// 2. 指定题库模式（mode=1 且 bankId 非空，notIn 排除已用题）
// 3. 全库随机（notIn excludeIds + ORDER BY RAND() LIMIT 1）
```

掌握度映射（/mastery/{userId}）：

```java
double score = switch (row.getStatus() == null ? "" : row.getStatus()) {
    case "mastered" -> 1.0;
    case "learning" -> 0.5;
    case "weak" -> 0.2;
    default -> 0.3;
};
```

### 9. Flyway 迁移清单（V1~V9）

| 版本 | 文件 | 内容 |
|---|---|---|
| V1 | create_user_table | 用户表 |
| V2 | create_question_bank_tables | 题目/题库/关联表 |
| V3 | create_judge_tables | 提交/判题结果/测试用例 |
| V4 | init_algorithm_questions | 算法题初始化数据 |
| V5 | create_interview_tables | 面试会话/对话记录 |
| V6 | create_memory_tables | 记忆卡/画像/摘要 |
| V7 | create_user_question_mastery | 用户题目掌握度 |
| V8 | add_review_count_to_mastery | 掌握度加复习次数列 |
| V9 | create_memory_review_tables | 复习流水 review_attempt_log |

## 面试怎么讲

**Q1：为什么题库、判题、记忆四个子域放一个服务而不继续拆？**
答：按「数据亲和 + 变更频率」划界。四个子域共享 question 表和 ES 索引，拆开会造成跨服务 join 和分布式事务；它们一起构成「学习资产平台」，与面试的会话编排职责正交。微服务不是越细越好，4C16G 单机上多一个 JVM 就多 500m 起步的内存税。

**Q2：混合检索为什么用 RRF 而不是分数加权？**
答：向量 cosine 与 BM25 分数量纲不同不可直接相加。RRF 只看排名：`Σ1/(k+rank)`，k=60 是经验值，对异常分数鲁棒且无需调权。我们向量/BM25 各取 Top-20 融合出 Top-10，再交给 Cross-Encoder 精排——召回重覆盖、精排重精度，两级各司其职。任一路失败降级另一路，保证可用性。

**Q3：Flyway 为什么只让一个服务跑？**
答：schema 是全局共享资源，多服务同时 migrate 会竞争 flyway_schema_history 锁，且版本归属不清。我们指定题库服务为「迁移属主」独占 V1~V9，其他服务只消费表结构。这与「ES 向量索引 initialize-schema 只在题库服务开 true」是同一个原则：**共享资源的创建权收敛到单点**。

## 复习检查清单

- [ ] 能列出四个子域及各自核心类（admin/judge/agent/memory）
- [ ] 记住混合检索参数：20/20/10、阈值 0.5、RRF k=60
- [ ] 能背出 /api/internal 五个端点与抽题三级策略
- [ ] 能讲三级行为信号（浏览/已背诵/作答）与「1 天内强制验证」的设计动机
- [ ] 知道 Flyway V1~V9 归属本服务、ES 向量索引 initialize-schema 单点开启
- [ ] 能说出 QuickAsk 的工具白名单与面试官白名单的差异
- [ ] 记住语义缓存参数：cosine ≥ 0.95、TTL 1h、个性化答案不进全局缓存
- [ ] 能解释 ORDER BY RAND() 抽题在 MVP 数据量下可接受、大表需换随机策略
- [ ] 知道判题沙箱双实现：DockerCodeSandbox 真实执行 / MockCodeSandbox 降级
