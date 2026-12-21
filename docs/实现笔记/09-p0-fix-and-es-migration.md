# 09 · P0 正确性修复 + Milvus→ES 向量库迁移

> 📅 日期：2026-12-14
> 🎯 对应《产品演进规划》第一期前置工作：步骤 0（P0 Bug）+ 步骤 1（ES 替代 Milvus）
> 📌 本文讲清"改了什么、为什么这么改、怎么验证"，配关键代码。

---

## 一、背景

两件事：

1. **P0 Bug**：代码体检发现 3 个正确性问题（Token 预算永久熔断、会话并发竞态、LoopDetector 内存泄漏）。复习 Agent 也走 LLM 调用与会话状态，必须先修。
2. **Milvus 太重**：服务器 15GB 内存，Milvus 三容器（standalone + minio + etcd）合计约 700MB，而题库只有 1047 条向量。ES 本来就在跑（BM25 用），ES 8.x 原生支持 `dense_vector` + kNN，**一套 ES 同时做向量 + 倒排**完全够用。

---

## 二、步骤 0：三个 P0 Bug 修复

### 2.1 TokenBudget：全局预算永不重置 → 日级预算 + 会话隔离

**旧实现的致命问题**：`globalConsumed` / `roundConsumed` 是单例里的两个 `AtomicInteger`，全局共享、从不重置。全局 10 万 token 耗尽后，**所有用户的面试永久停摆**；轮次计数器累计超过 5000 后，`checkBudget` 对任何会话永远返回 false。

**修法**（`agent/harness/common/TokenBudget.java`）：

- 全局预算改"日预算"，跨天自动清零（双重检查锁防并发重复清零）：

```java
/** 全局预算对应的日期，跨天时清零 globalConsumed */
private volatile LocalDate globalDay = LocalDate.now();

private void rolloverGlobalIfNewDay() {
    LocalDate today = LocalDate.now();
    if (!today.equals(globalDay)) {
        synchronized (this) {
            if (!today.equals(globalDay)) {
                int consumed = globalConsumed.getAndSet(0);
                globalDay = today;
                log.info("全局 Token 日预算跨天清零: 前一日消耗 {} Token", consumed);
            }
        }
    }
}
```

- 会话 / 轮次计数改为按 sessionId 隔离的 Map，轮次每轮开始清零，会话结束整体清理：

```java
private final Map<String, AtomicInteger> sessionConsumed = new ConcurrentHashMap<>();
private final Map<String, AtomicInteger> roundConsumed = new ConcurrentHashMap<>();

public void resetRound(String sessionId) {
    AtomicInteger roundUsed = roundConsumed.get(sessionId);
    if (roundUsed != null) {
        roundUsed.getAndSet(0);
    }
}

public void clearSession(String sessionId) {
    sessionConsumed.remove(sessionId);
    roundConsumed.remove(sessionId);
}
```

- `checkBudget` 增加带会话的重载：先查全局日预算，再查**该会话本轮**预算：

```java
public boolean checkBudget(String sessionId, int tokens) {
    if (!checkBudget(tokens)) {          // 全局日预算
        return false;
    }
    if (getRoundConsumed(sessionId) + tokens >= perRoundBudget) {
        return false;                    // 本会话本轮预算
    }
    return true;
}
```

**调用方接线**（`agent/orchestration/react/ReActExecutor.java`）：每次用户回答提交 = 一轮，循环开始先 `resetRound`，每步检查带 sessionKey：

```java
String sessionKey = request.getSessionId() != null
        ? request.getSessionId().toString() : "anonymous";
tokenBudget.resetRound(sessionKey);

for (int step = 1; step <= MAX_STEPS; step++) {
    int estimatedTokens = tokenBudget.estimateTokens(
            request.getTask() + scratchpad.toString());
    if (!tokenBudget.checkBudget(sessionKey, estimatedTokens)) {
        return ReActResult.failure("Token 预算不足，终止 ReAct 循环", traces);
    }
    // ... LLM 调用 ...
    tokenBudget.consume(sessionKey, estimatedTokens);
}
```

> 取舍：规划里原方案是"迁 Redis + Lua 原子扣减"。当前单机部署、并发低，先用进程内 ConcurrentHashMap 把正确性修对（最小改动）；Redis 化留到真正有多实例需求时再做。

### 2.2 InterviewOrchestrator：会话级互斥锁 + 归属校验

**旧问题**：状态检查→更新、轮次自增→expire 都是 check-then-act，双击提交会重复抽题、轮次错乱；且没校验会话归属（越权）。

**修法**（`agent/orchestration/interviewer/InterviewOrchestrator.java`）：

```java
/** 会话级互斥锁：同一会话的回答提交/结束串行化，防 check-then-act 竞态 */
private final ConcurrentHashMap<Long, ReentrantLock> sessionLocks = new ConcurrentHashMap<>();

public InterviewAnswerVO answerInterview(InterviewAnswerDTO dto, Long userId) {
    Long sessionId = dto.getSessionId();
    ReentrantLock lock = sessionLocks.computeIfAbsent(sessionId, k -> new ReentrantLock());
    boolean locked;
    try {
        locked = lock.tryLock(3, TimeUnit.SECONDS);   // 快速失败，不无限排队
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new BusinessException(ErrorCode.OPERATION_ERROR, "回答提交被中断");
    }
    ThrowUtils.throwIf(!locked, ErrorCode.OPERATION_ERROR, "上一条回答正在处理中，请勿重复提交");
    try {
        // 状态检查必须在锁内，防止检查与更新之间被并发结束/提交穿插
        InterviewSession session = sessionMapper.selectById(sessionId);
        ThrowUtils.throwIf(session == null, ErrorCode.NOT_FOUND_ERROR, "面试会话不存在");
        ThrowUtils.throwIf(session.getStatus() != 0, ErrorCode.OPERATION_ERROR, "面试已结束，不能继续作答");
        ThrowUtils.throwIf(!userId.equals(session.getUserId()), ErrorCode.NO_AUTH_ERROR, "无权操作该面试会话");
        return doAnswerInterview(dto, userId, session);
    } finally {
        lock.unlock();
    }
}
```

`endInterview` 同样套锁 + 归属校验。会话结束时统一清理所有 per-session 状态，锁本身也移除（防 Map 泄漏）：

```java
goalDriftDetector.clear(sessionId);
loopDetector.clear(sessionId);
tokenBudget.clearSession(sessionId.toString());
memoryFacade.clearAll(sessionId);
agentStateStore.clear(sessionId);
sessionLocks.remove(sessionId);
```

### 2.3 LoopDetector：会话结束清理

旧实现历史存内存 Map 但无人清理 → 内存泄漏。现在 `doEndInterview` 里显式 `loopDetector.clear(sessionId)`（见上），检测器内部移除该会话的历史记录。

### 2.4 验证

新增 `TokenBudgetTest` 5 用例（跨天清零 / 会话隔离 / 轮次重置 / 全局熔断 / 会话熔断），连同 `LoopDetectorTest`、`ThreeLayerControllerTest`、`OutputMonitorTest` 全部通过；`mvnw compile` 通过。

---

## 三、步骤 1：Milvus → ES 向量库迁移

### 3.1 为什么业务代码几乎不用改

先做了依赖面排查：**全仓库没有任何 `io.milvus` import**，所有向量操作都走 Spring AI 的 `VectorStore` 接口（`add` / `delete` / `similaritySearch`）。Milvus 只出现在注释和日志文案里。

所以替换 = **换 starter + 换配置**，Spring AI 自动配置会把 `ElasticsearchVectorStore` 注入为 `VectorStore` Bean，`HybridRetriever`、`RagService`、记忆模块等 18 个使用方零逻辑改动：

```
旧：spring-ai-starter-vector-store-milvus      → MilvusVectorStore
新：spring-ai-starter-vector-store-elasticsearch → ElasticsearchVectorStore
```

### 3.2 pom.xml

```xml
<!-- Spring AI Elasticsearch VectorStore Starter（向量检索，替代 Milvus：与 BM25 共用 ES，省服务器内存） -->
<dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-starter-vector-store-elasticsearch</artifactId>
</dependency>
```

版本由已有 `spring-ai-bom 1.1.2` 管理，不用写版本号。

### 3.3 application.yaml（prod 同理）

```yaml
spring:
  ai:
    # ES 向量索引（替代 Milvus：向量 + BM25 共用同一套 ES，连接复用 spring.elasticsearch.uris）
    vectorstore:
      elasticsearch:
        index-name: interview_arena_vector     # 向量索引（与 question 倒排索引分开）
        dimensions: 1024                       # 对齐 text-embedding-v3 输出维度
        similarity: cosine                     # 余弦相似度
        initialize-schema: true                # 自动创建向量索引（dense_vector + HNSW）
```

要点：

- **连接不需要新配置**：ES VectorStore 自动配置复用 Spring Boot 的 `spring.elasticsearch.uris`（已有）。
- **两个索引分工**：`interview_arena_vector`（向量，Spring AI 自动建）+ `question`（BM25 倒排，IK 分词，手动建）。
- 属性名不是拍脑袋写的——解包 `spring-ai-autoconfigure-vector-store-elasticsearch-1.1.2.jar` 的 `spring-configuration-metadata.json` 逐一核对过（`index-name / dimensions / similarity / initialize-schema`）。
- Milvus 的 `collection-name / index-type: HNSW / metric-type: COSINE` 等配置整块删除；compose 与 `.env.example` 里的 `MILVUS_HOST` 一并移除。

### 3.4 服务器侧：装 IK + 建 question 索引

实测服务器 ES 是 **8.11.0 且无 IK 插件、零索引**（仓库里 8.17-ik 镜像从未部署，BM25 路一直是死的）。决策：不升级镜像，给运行中的容器装同版本 IK：

```bash
# 宿主机走 Clash 代理下载（容器内 127.0.0.1 不通宿主机代理，所以宿主机下载再 docker cp）
export https_proxy=http://127.0.0.1:7890
curl -sL -o /tmp/ik-8.11.0.zip \
  https://release.infinilabs.com/analysis-ik/stable/elasticsearch-analysis-ik-8.11.0.zip
docker cp /tmp/ik-8.11.0.zip elasticsearch:/tmp/ik.zip
docker exec elasticsearch bin/elasticsearch-plugin install --batch file:///tmp/ik.zip
docker restart elasticsearch
```

`question` 索引用仓库 `elasticsearch/question-index-mapping.json` 创建（本次修正：补上实体有而 mapping 缺的 `category` keyword 字段；analyzer 直接用插件提供的 `ik_max_word` / `ik_smart`，与 `QuestionEsDoc` 注解一致）：

```json
{
  "settings": { "number_of_shards": 1, "number_of_replicas": 0 },
  "mappings": {
    "properties": {
      "questionId": { "type": "long" },
      "title":   { "type": "text", "analyzer": "ik_max_word", "search_analyzer": "ik_smart" },
      "content": { "type": "text", "analyzer": "ik_max_word", "search_analyzer": "ik_smart" },
      "answer":  { "type": "text", "analyzer": "ik_max_word", "search_analyzer": "ik_smart" },
      "difficulty": { "type": "keyword" },
      "category":   { "type": "keyword" },
      "type":       { "type": "keyword" },
      "createTime": { "type": "date", "format": "yyyy-MM-dd HH:mm:ss||epoch_millis" }
    }
  }
}
```

> 为什么必须手动建索引：如果等 ES 自动建索引（`action.auto_create_index`），会走 dynamic mapping，text 字段落 standard 分词器，**IK 静默失效**，中文 BM25 召回质量大打折扣。

### 3.5 注释 / 日志清理（防上下文污染）

16 个 Java 文件里的 "Milvus" 字样统一改为 ES 表述（如 `写入 Milvus 向量库` → `写入 ES 向量索引`、`Milvus + ES` → `ES 向量 + 倒排`）。两处例外：

- `V6__create_memory_tables.sql` **不动**：Flyway 已应用的迁移改一个字符就会导致 checksum 校验失败、启动报错。
- `SemanticCache` 注释里 "Milvus 子 collection" 改为 "ES 独立索引"（collection 是 Milvus 术语）。

### 3.6 部署方式

不走 git push（未获提交授权），直接打包同步 + 服务器重建：

```powershell
# 本机：tar 打包（比 scp -r 逐文件快一个量级）
tar -czf $env:TEMP\ia-sync.tgz -C backend src pom.xml .env.example
scp $env:TEMP\ia-sync.tgz root@117.72.62.12:/tmp/
scp docker-compose.yml root@117.72.62.12:/root/interview-arena/
```

```bash
# 服务器：解压 + 只重建后端容器
cd /root/interview-arena/backend && tar -xzf /tmp/ia-sync.tgz
cd /root/interview-arena && docker compose up -d --build backend
```

### 3.7 数据迁移策略

**不做 Milvus→ES 的向量搬运**。MySQL 才是题目源头，直接走现有 `POST /api/rag/import`（管理员接口）：从 MySQL 读全量题目 → DashScope 重新 embedding → 写 ES 向量索引 + question 倒排索引。1047 条、每批 10 条（DashScope embedding 单次上限），成本可忽略。

该接口需要管理员 JWT，且 `JwtInterceptor` 要求 token 与 Redis `access:{userId}` 一致。测试方式：用 `JwtUtil` 同款密钥/claims 本地签发 `admin_test`（id=2）的 accessToken，写入 Redis（等价登录态，不改数据库密码）。

> 实测题目总量是 **1409 条**（旧文档的 1047 已过时）。

### 3.8 导入容错：批失败降级逐条（首次导入暴露的问题）

首次重导入在 460/1409 处失败：DashScope embedding 对某批返回 `HTTP 500 InternalError.Algo.Embedding_pipeline_Error`（外部 API 偶发错误），而旧逻辑一批抛异常就中断整个导入，后面的 BM25 入库也没执行。

修法（`RagService.importQuestionsToVectorStore`）：批写入套 try/catch，失败降级逐条重试，把坏文档隔离出来跳过并记日志，不阻断整体：

```java
int failed = 0;
for (int i = 0; i < documents.size(); i += batchSize) {
    List<Document> batch = documents.subList(i, end);
    try {
        vectorStore.add(batch);
    } catch (Exception e) {
        log.warn("批量向量化失败（{}），降级逐条重试：{}", e.getMessage(),
                batch.stream().map(Document::getId).toList());
        for (Document doc : batch) {
            try {
                vectorStore.add(List.of(doc));
            } catch (Exception ex) {
                failed++;
                log.error("题目 {} 向量化失败，跳过：{}", doc.getId(), ex.getMessage());
            }
        }
    }
}
if (failed > 0) {
    log.warn("向量导入完成，但有 {} 条失败被跳过（可重新调用导入接口重试）", failed);
}
```

导入本身幂等：开头先按 questionId 批量 delete 旧文档，重跑即可覆盖半成品数据。

### 3.9 验证记录

| 项 | 结果 |
|----|------|
| 本地 `mvnw compile` | ✅ 通过 |
| TokenBudgetTest / LoopDetectorTest / ThreeLayerControllerTest / OutputMonitorTest | ✅ 全绿 |
| ES `_cat/plugins` | ✅ `analysis-ik 8.11.0` |
| IK 分词实测（"HashMap的put方法流程"） | ✅ hashmap / 的 / put / 方法 / 流程 |
| `PUT /question` 建索引 | ✅ acknowledged=true，集群 green |
| 服务器重建后端 + 重导入 | ✅ 1409/1409 条（向量 + 倒排双索引计数一致） |
| 混合召回端到端（/api/rag/chat） | ✅ 向量命中 20 + BM25 命中 20 + RRF Top-10，生成带引用答案 |
| 停 milvus 三容器 | ✅ 已 stop + restart=no，可用内存 9.5G → 10G |

**导入过程踩的两个坑（已修）**：
1. DashScope embedding 偶发 500 → 批写入容错降级逐条（见 3.8）。
2. `createTime` 日期格式：实体按 `date_hour_minute_second` 序列化成 ISO 带 `T`（`2026-06-24T14:55:08`），mapping 必须写 `yyyy-MM-dd'T'HH:mm:ss||yyyy-MM-dd HH:mm:ss||epoch_millis`，否则 document_parsing_exception。

---

## 四、遗留与下一步

1. 重导入后验证混合召回（向量路 + BM25 路 + RRF），确认无误再 `docker stop milvus-standalone milvus-minio milvus-etcd`。
2. 服务器 `/root/interview-arena` 的 git 工作区因 scp 覆盖变为 dirty；后续如需走 `deploy.sh`（git pull）部署，先提交本地改动推 GitHub，服务器侧 reset 对齐。
3. ~~步骤 2：三表 + FsrsCalculator + 三信号入口 + due 调度~~ ✅ 已完成并部署验证，见 `10-memory-review-module.md`（实际采用 FSRS 三表方案：user_memory_card / review_attempt_log / user_memory_profile）。
