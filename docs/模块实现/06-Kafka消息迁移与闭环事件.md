# 06 - Kafka 消息迁移与闭环事件

> RabbitMQ 全移除，Kafka 成为全栈唯一消息总线（Java + Python 共用）。
> 本文记录 topic 规划、@RetryableTopic 原理、序列化坑、双监听器与学习闭环。

---

## 职责定位

- 异步解耦：判题、记忆抽取、报告生成不阻塞 HTTP 主链路。
- 跨语言事件总线：Java（spring-kafka）与 Python（aiokafka）通过统一 JSON 信封互通。
- 闭环骨架：`job.target.selected → 学习路径 → tutor.knowledge.learned → FSRS 建卡 → 面试 → interview.report.ready → 反哺匹配分/补弱清单`。

## 关键文件

- `backend/arena-question-service/.../judge/mq/JudgeMqConfig.java`、`JudgeProducer.java`、`JudgeConsumer.java`
- `backend/arena-question-service/.../memory/mq/MemoryMqConfig.java`、`MemoryExtractEvent.java`、`MemoryExtractConsumer.java`、`TutorLearnedConsumer.java`
- `backend/arena-question-service/.../memory/service/MemoryCardService.java`（extract 事件生产方）
- `backend/arena-interview-service/.../orchestration/interviewer/InterviewKafkaConfig.java`、`KafkaReportProducer.java`、`KafkaReportConsumer.java`
- `services-python/common/kafka_bus.py`（KafkaBus + build_event 信封 + topic 常量）
- `services-python/arena-job-service/app/events.py`、`app/routers/targets.py`
- `services-python/arena-deeptutor-service/app/events.py`、`app/routers/lesson.py`
- `docker-compose.yml`（agent-insight-kafka 双监听器）

## 实现要点

### 1. Topic 总表（全部实测自源码常量）

| Topic | 分区 | 生产者 | 消费者（group） | 载荷 |
|---|---|---|---|---|
| arena.judge.submit | 3 | JudgeProducer（question） | JudgeConsumer（arena-judge） | submissionId 字符串（key 也是它） |
| arena.memory.extract | 3 | MemoryCardService（question） | MemoryExtractConsumer（arena-memory-extract） | MemoryExtractEvent JSON |
| arena.interview.report.ready | 3 | KafkaReportProducer（interview） | KafkaReportConsumer（arena-interview-report）；Python job/tutor（group=服务名） | Java 侧 {sessionId,userId,timestamp}；Python 处理器兼容 weakPoints/reportId 等扩展字段 |
| arena.tutor.knowledge.learned | - | Python tutor lesson.py | TutorLearnedConsumer（arena-tutor-learned） | build_event 信封 + knowledgePoint/topic/relatedTags/score |
| arena.job.target.selected | - | Python job targets.py | Python tutor events.py | 信封 + jobId/jobTitle/skills/resumeSkills/jdText |
| arena.interview.question.events | 3 | （预留，后续迭代） | - | InterviewKafkaConfig 已建 topic |
| arena.observability.traces | - | 可观测链路 | ClickHouse 链路 | kafka_bus.py 常量 |

命名规范统一 `arena.*`；原 RabbitMQ 的 judge.queue、memory.exchange→memory.extract.queue、interview-report-events 分别迁到前三行（report topic 由 `interview-report-events` **更名**为 `arena.interview.report.ready`）。

### 2. @RetryableTopic 阶梯重试 + DLT（替代手动 ACK + 死信队列）

```java
@RetryableTopic(
        attempts = "3",
        backoff = @Backoff(delay = 2000, multiplier = 2.0),
        topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE)
@KafkaListener(topics = JudgeMqConfig.JUDGE_TOPIC, groupId = "arena-judge")
public void consume(String message) { ... judgeService.doJudge(submissionId); }

@DltHandler
public void handleDlt(String message) {
    // 重试耗尽：把提交标记为 RUNTIME_ERROR，人工可排查重放
    submission.setStatus(JudgeStatus.RUNTIME_ERROR.getValue());
    submissionService.updateById(submission);
}
```

原理：spring-kafka 自动创建阶梯重试 topic（`-retry-0/-retry-1...`，延迟 2s→4s→8s），消费抛异常转发下一级；耗尽进 `-dlt`，由 `@DltHandler` 兜底。**非阻塞重试**——重试消息在独立 topic 排队，不卡住主 topic 后续消息（对比 @Retryable 的线程内 sleep 阻塞）。MemoryExtractConsumer 同款配置，DLT 只记日志待人工重放。

### 3. 消息体设计与幂等

- 判题只发 ID 字符串：消息体小、消费者查库拿最新状态、天然幂等。
- 记忆抽取幂等三重保障（MemoryExtractConsumer）：① `extracted_flag` 已置位直接返回；② ES 文档 ID 确定性 `attemptId + "#" + i`，重投覆盖同一文档不追加重复；③ `markExtracted` 条件 UPDATE（0→1）。另一个坑：**ES bulk 不抛项级错误**，必须显式检查 `bulkResponse.errors()`，否则失败也会被标记已抽取。
- Python 信封统一 `build_event`：`{eventId(uuid), eventType, occurredAt(ISO-8601), traceId, userId, **data}`。

### 4. 序列化坑：LocalDateTime → String

```java
// MemoryExtractEvent.java
// occurredAt 用 ISO-8601 字符串，避免 Kafka JsonSerializer 默认
// ObjectMapper 缺少 JavaTimeModule 导致 LocalDateTime 序列化失败。
public record MemoryExtractEvent(
        String attemptId, Long userId, Long questionId,
        String questionTitle, String standardPoints,
        String userAnswer, String occurredAt) {}
```

spring-kafka JsonSerializer 内部的 ObjectMapper 默认没注册 JavaTimeModule，record 里放 LocalDateTime 直接序列化异常。修法不是全局改序列化器，而是**事件契约用 String 时间**，消费端 `LocalDateTime.parse(...).truncatedTo(SECONDS)`（ES date 默认格式拒绝纳秒，也要截断）。消费端配置 `spring.json.trusted.packages: "*"` 放行反序列化包名。

### 5. 报告事件：异步发送防 504 + 跨语言消费

KafkaReportProducer：`@Async` 独立线程 + `orTimeout(3, SECONDS)` + whenComplete 记日志，Kafka 挂了只降级告警，HTTP 主线程立即返回（曾因同步等 metadata 导致 504）。Java 消费者做 consolidate + PDF；Python job 的 handle_report_ready 把命中 JD 技能的薄弱点每个 -2 分下调匹配分；Python tutor 按 `eventType` 分发（Java 现产的最小载荷 {sessionId,userId,timestamp} 无 weakPoints，Python 侧字段按可选处理，扩展字段属后续迭代）。

### 6. 学习闭环：TutorLearnedConsumer 适配 Python 信封

Python 发扁平信封（userId 驼峰），消费者兼容 `user_id`/`userId` 两种写法；题目关联优先级：显式 `question_ids` → 按 topic/knowledgePoint/relatedTags **标题 like 匹配兜底（每关键词 LIMIT 3）**；建卡调 `memoryCardService.markMemorized`（口径同"已背诵"：首次验证复习强制 1 天内）。消费异常 catch 记日志不抛出（建卡失败可容忍，不进重试）。

### 7. 双监听器（容器网络的关键配置）

```yaml
KAFKA_LISTENERS: EXTERNAL://0.0.0.0:9092,INTERNAL://0.0.0.0:29092,CONTROLLER://0.0.0.0:9093
KAFKA_ADVERTISED_LISTENERS: EXTERNAL://127.0.0.1:9092,INTERNAL://agent-insight-kafka:29092
```

宿主机进程连 `127.0.0.1:9092`（EXTERNAL），Docker 网络内的微服务连 `agent-insight-kafka:29092`（INTERNAL）。**advertised 地址决定客户端二次连接的目标**——只配一个监听器时，容器内服务拿到 127.0.0.1 的 advertised 地址会连到自己。compose 里 Java/Python 服务的 KAFKA_BOOTSTRAP 全部指向 INTERNAL。KRaft 单节点（broker+controller），堆 `-Xms256m -Xmx512m`，容器 1g。

## 配置说明

- Java producer：StringSerializer + JsonSerializer；consumer：JsonDeserializer、`auto-offset-reset: earliest`、trusted.packages "*"。
- Python：aiokafka，producer `acks=1`、10s 超时，不可用降级日志；consumer `auto_offset_reset="latest"`、自动提交、断连 10s 退避重连、单条异常不中断循环。
- topic 由 Java `NewTopic` Bean 声明（3 分区 1 副本），Python 只发不建（依赖 broker 自动创建或 Java 已建）。

### 8. 记忆抽取幂等关键片段（MemoryExtractConsumer）

```java
// 1. 幂等校验（防 MQ 重投重复抽取）
ReviewAttemptLog logRow = attemptLogMapper.selectOne(new QueryWrapper<ReviewAttemptLog>()
        .eq("attempt_id", event.attemptId()));
if (logRow == null || logRow.getExtractedFlag() == 1) {
    return;
}
...
String docId = event.attemptId() + "#" + i;   // 2. 确定性 ES 文档 ID
...
var bulkResponse = esClient.bulk(bulk.build());
if (bulkResponse.errors()) {                 // bulk 项级错误必须显式检查
    throw new IllegalStateException("ES bulk 写入存在失败项: " + firstError);
}
attemptLogMapper.markExtracted(event.attemptId());  // 3. 条件置位 0→1
```

### 9. Python 统一事件信封（common/kafka_bus.py）

```python
def build_event(event_type: str, user_id: int | None = None, **data) -> dict:
    """统一事件信封：eventId / eventType / occurredAt / traceId / userId + 业务载荷。"""
    return {
        "eventId": uuid.uuid4().hex,
        "eventType": event_type,
        "occurredAt": datetime.now(timezone.utc).isoformat(),
        "traceId": get_trace_id(),
        "userId": user_id,
        **data,
    }
```

### 10. RabbitMQ → Kafka 迁移对照

| 原 RabbitMQ | 现 Kafka | 死信处理变化 |
|---|---|---|
| judge.queue（手动 ACK + 死信队列） | arena.judge.submit | @RetryableTopic + @DltHandler 标记 RUNTIME_ERROR |
| memory.exchange → memory.extract.queue / memory.extract.dlq | arena.memory.extract | DLT arena.memory.extract-dlt 记日志待重放 |
| interview-report-events（topic 名） | arena.interview.report.ready（更名统一 arena.*） | 消费 catch 记日志（报告可重生成） |

## 面试怎么讲

**Q1：为什么从 RabbitMQ 迁到 Kafka 统一总线？**
答：三个理由：① 原来判题走 RabbitMQ、报告走 Kafka 双轨维护两套连接/监控；② 报告事件要多消费者组并行消费（Java 报告 + Python 匹配反哺 + Python 补弱），Kafka 的 group 广播语义天然支持，RabbitMQ 要建多个队列绑定；③ Python 侧 aiokafka 一个库覆盖生产消费。代价是没有 RabbitMQ 灵活的 routing key，但我们的事件都是 topic 级广播，用不上。

**Q2：@RetryableTopic 和 @Retryable 有什么本质区别？**
答：@Retryable 是线程内阻塞重试，重试期间占住消费线程、卡住分区后续消息；@RetryableTopic 把失败消息转发到独立重试 topic（带延迟阶梯 2s/4s/8s），主 topic 继续消费，耗尽进 -dlt 由 @DltHandler 兜底标记状态。这是「非阻塞重试」，等价于 RabbitMQ 死信+TTL 方案但由框架托管。

**Q3：跨语言事件契约怎么保证不踩坑？**
答：三条实践：时间一律 ISO-8601 字符串（Java JsonSerializer 缺 JavaTimeModule 的教训）；统一信封 eventId/eventType/occurredAt/traceId/userId；消费端宽容解析（兼容驼峰/下划线、可选字段缺省）。再配合业务幂等（extracted_flag + 确定性 ES 文档 ID + 条件 UPDATE），重投不产生副作用。

## 复习检查清单

- [ ] 能默写 5 个核心 topic 及生产/消费方与 group
- [ ] 能讲 @RetryableTopic 阶梯重试原理（2s×2 三次、-retry/-dlt、非阻塞）
- [ ] 记住 occurredAt 用 String 的原因与 ES 纳秒截断细节
- [ ] 能背记忆抽取幂等三重保障 + bulk errors 显式检查
- [ ] 能解释双监听器 advertised.listeners 的二次连接机制
- [ ] 能画出「目标岗位→学习→建卡→面试→反哺」闭环事件链
