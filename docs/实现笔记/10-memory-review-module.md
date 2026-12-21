# 10 · 学习行为记忆模块（第一期模块1：FSRS 复习闭环）

> 📅 日期：2026-12-14
> 🎯 对应《产品演进规划》第一期步骤 2/3/4：三张表 + FSRS 引擎 + 三信号入口 + 提交答案 AI 分析 + MQ 记忆抽取管线 + 前端作答窗口与复习中心。
> 📌 架构口径：**MySQL 确定性管 FSRS 曲线 + Redis 管心跳/提醒 + RabbitMQ 异步解耦 + ES 纯 ADD-only 记忆追加 + 大模型读时时间线推理**。

---

## 一、数据模型（V9 迁移，三张表各司其职）

| 表 | 职责 | 关键设计 |
|----|------|---------|
| `user_memory_card` | FSRS 唯一状态源，驱动曲线与排期 | `uk_user_question` 唯一键；`idx_user_due(user_id, next_review_at)` 到期扫描索引；`version` 乐观锁 |
| `review_attempt_log` | 不可变流水（只追加） | `attempt_id` UUID 唯一键做 MQ 幂等；`stability_after` 快照画历史曲线跳跃点；`extracted_flag` 标记异步抽取进度；也是未来 SFT 轨迹采集口子 |
| `user_memory_profile` | 长期画像（极低频更新） | user_id 主键，读时加缓存 |

FSRS 核心字段：`state`(0 New/1 Learning/2 Review/3 Relearning)、`stability` S（天，留存率降到 90% 所需天数）、`difficulty` D（1~10）、`reps`/`lapses`。

> 与旧表关系：`user_question_mastery`（V7"我学会了"）保留兼容，标记已背诵时由后端 upsert，前端旧徽标不受影响。

## 二、FSRS-5 引擎（纯数学，0 LLM）

`memory/fsrs/FsrsCalculator.java`，19 维开源默认权重，三个公开能力：

```java
// 1. 单次复习 → 新状态 + 下次排期
ScheduleResult review(CardState current, int rating, LocalDateTime now)
// 2. 任意时刻留存率 R(t,S) = (1 + 19/81 * t/S)^(-0.5)
double retrievability(double elapsedDays, double stability)
// 3. 前端遗忘曲线坐标（未来 N 天百分比点位）
List<CurvePoint> generateCurvePoints(double stability, int forecastDays)
```

关键分支：
- **首评**（state=0）：S 取评级对应初始权重 W[rating-1]，D 由 `W4 - e^(W5*(rating-1)) + 1` 给出；
- **成功回忆**：S 按 `(11-D) * S^(-W9) * (e^(W10*(1-R))-1)` 放大，Hard 乘 W15 打折、Easy 乘 W16 加成；
- **遗忘 Again**：lapses+1、state=Relearning，S 用遗忘公式重算且 `min(新S, 旧S)`（忘了只会更不熟），**6 小时后重测**而非进长间隔；
- 间隔反推：`I = S/FACTOR * (0.9^(1/DECAY) - 1)`，目标留存率 0.90。

**评级不由 LLM 直接给**（防 prompt 诱导满分）：LLM 只输出 0-100 分，Java 确定性映射：

```java
public static int mapRating(int score) {
    if (score < 40) return 1;   // Again
    if (score < 70) return 2;   // Hard
    if (score < 90) return 3;   // Good
    return 4;                   // Easy
}
```

单元测试 `FsrsCalculatorTest` 7 用例：首评初始化 / Again 6小时重测 / 按时复习 S 放大 / 遗忘回退 / 难度边界 / 曲线单调且第 S 天≈90% / 非法评级。

## 三、三种行为信号（不等价处理）

| 信号 | 入口 | 处理 |
|------|------|------|
| 浏览心跳（弱） | `POST /api/memory/browse/heartbeat` | 前端每 15s 上报（`document.visibilityState==='visible'` 才计，防挂机）。Redis `mem:browse:{u}:{q}` INCRBY 累加，≥180s 且 setIfAbsent 防重 → 只标 `mem:candidate:{u}:{q}` 候选标记（7 天 TTL），**不建卡不进复习队列** |
| 点击已背诵（中） | `POST /api/memory/memorized` | 立即建卡，rating=Good 走 FSRS，但 `forceNextReviewAt = now+1天` 覆盖算法排期——**声明与验证分离**，1 天内必须客观验证。已有 reps>0 的卡不重置曲线 |
| 提交答案（强） | `POST /api/memory/answer/submit` | LLM 评分 → 评级映射 → FSRS 更新 → 写流水 → 发 MQ 抽取事件，返回分数/点评/命中要点/缺口/下次排期 |

提交流程（`MemoryController.submitAnswer`）：

```java
// 1. 客观评分（显式 defaultOptions 覆盖 model，见下方模型选择说明）
ScoreResult score = scoreService.score(question, req.answer());
int rating = AnswerScoreService.mapRating(score.score());
// 2. FSRS 更新 + 不可变流水（attemptId = UUID）
ReviewOutcome outcome = cardService.recordAnswerReview(userId, questionId, rating,
        duration, req.answer(), score.feedback(), attemptId);
// 3. 异步记忆抽取（失败不阻断答题）
cardService.sendExtractEvent(attemptId, userId, question, req.answer());
```

评分模型配置注意：**不复用 `fallbackChatClient`**（已知缺陷：未覆盖 model，降级实际同主模型）。新建 `memoryScoreChatClient`：

```java
builder.defaultOptions(OpenAiChatOptions.builder()
        .model(scoreModel)      // interview.memory.score-model，默认 qwen-plus
        .temperature(0.1).build())
```

> 🔴 **实测纠正（2026-12-14）**：原计划走廉价模型 qwen-turbo，但本账号 turbo **无配额**——单条"你好"也持续 429 limit_requests，Spring AI 默认重试 10 次×15s 导致请求悬挂 ~150s。故评分/抽取默认改 **qwen-plus**（RAG 链路已验证可用），配置项 `interview.memory.score-model` 保留，账号开通廉价模型配额后一行切回。

LLM 评分失败**抛业务异常而非静默给分**——错误分数会永久污染 FSRS 曲线。

## 四、并发安全：乐观锁条件 UPDATE

FSRS 更新是"读状态→算新值→写回"，双击/并发复习会竞态。不用分布式锁，用 version 条件更新 + 重读重试：

```java
@Update("UPDATE user_memory_card SET state=#{card.state}, ..., version=version+1 "
      + "WHERE id=#{card.id} AND version=#{expectedVersion}")
int updateByVersion(@Param("card") UserMemoryCard card,
                    @Param("expectedVersion") int expectedVersion,
                    @Param("addSeconds") int addSeconds);
```

`reviewCard` 循环最多 3 次：影响行数=1 才写流水返回；=0 重读卡片重算。建卡并发由唯一键兜底（DuplicateKeyException → 重读）。

## 五、到期调度与提醒（第一期不做 WebSocket 强制跳转）

- 用户配置每日复习时间 `POST /api/memory/schedule/config {dailyTime:"HH:mm"}` → Redis Hash 存配置 + ZSet `mem:review:schedule`（member=userId，score=下次提醒毫秒时间戳）。
- `ReviewReminderScheduler` `@Scheduled(fixedDelay=60s)` 扫 `rangeByScore(0, now)` → 置位 `mem:reminder:{userId}`（TTL 24h）→ 重排明天同一时刻。
- 前端导航栏每 60s 轮询 `GET /api/memory/reminder`（pending || dueCount>0 亮红点）；进入复习中心 `POST /api/memory/reminder/ack` 清除。
- 今日队列 `GET /api/memory/review/today`：`next_review_at <= now` 走 `idx_user_due` 索引，按到期时间升序（逾期天然排前）。

## 六、MQ 异步记忆抽取管线（ADD-only）

```
提交答案 → memory.exchange → memory.extract.queue → MemoryExtractConsumer
                                     ↓ 失败 nack(requeue=false)
                              memory.dlx → memory.extract.dlq（人工排查重放）
```

- 独立 `memoryRabbitTemplate` / `memoryListenerFactory`（Jackson2JsonMessageConverter + 手动 ACK + prefetch 1），**不动判题链路的默认转换器**。
- 消费者四步：幂等检查（extracted_flag）→ 廉价模型结构化抽取（最多 3 条原子事实，强制 `topicEntity="大类::考点"`、`factType∈{BLIND_SPOT,MASTERED,PARTIAL}`、evidenceQuote 原样摘录防脑补）→ 批量 embedding → ES 追加。
- **幂等三重保障**：① flag 检查；② ES 文档 ID 确定性 = `attemptId#seq`（重投覆盖同一文档而非重复追加）；③ `markExtracted` 条件 UPDATE（0→1）。
- 索引 `interview_memory_observation` 启动时显式创建（`MemoryObservationIndexInitializer`，mapping 在 resources/elasticsearch/），防 ES 自动建索引丢 IK 与 dense_vector。

**实测踩坑（2026-12-14，首轮抽取验证暴露）**：抽取成功 3 条事实、flag 置 1，但 ES 文档数为 0。两个叠加原因：
1. `LocalDateTime.now().toString()` 带纳秒（`...T10:40:28.789851785`），mapping 的 `yyyy-MM-dd'T'HH:mm:ss` 格式拒收 → 每条 bulk item 都 document_parsing_exception；
2. **`esClient.bulk()` 对项级失败不抛异常**，消费者误判成功并 markExtracted。

修复三处：
```java
// ① 时间戳截断到秒
doc.put("created_at", event.occurredAt()
        .truncatedTo(ChronoUnit.SECONDS).toString());
// ② 显式检查 bulk 项级错误，有失败即抛异常 → nack 进死信，不置位
var bulkResponse = esClient.bulk(bulk.build());
if (bulkResponse.errors()) {
    String firstError = bulkResponse.items().stream()
            .filter(it -> it.error() != null)
            .map(it -> it.error().reason())
            .findFirst().orElse("unknown");
    throw new IllegalStateException("ES bulk 写入存在失败项: " + firstError);
}
```
③ mapping 资源文件 `created_at` 格式改 `strict_date_optional_time||epoch_millis`（兼容带/不带小数秒的 ISO）。注意：实测 ES 8.11 **不允许在线更新已有 date 字段的 format**（PUT _mapping 返回 400），存量索引靠①的秒级截断即可正常写入，新格式在未来重建索引时生效。

## 七、读时召回与组装（两处对参考方案的修正）

**修正1：ES 的 knn 与 collapse 不能同用** → 分组防挤占改 Java 侧（`MemoryObservationRetriever`）：
1. 路1 BM25 `function_score`（match fact_text + `exp` 时间衰减：14d 半衰、2d 宽限、weight 2、boost_mode sum）；
2. 路2 kNN（fact_vector，k=30，num_candidates=100，user_id filter）；
3. 合并去重 → 按 `topic_entity` 分组，每组只留最近 2 条 → 时间升序输出（旧盲区是否已攻克交给大模型读时推理）。

**修正2：不做 WebSocket 强制跳转**（见第五节，ZSet 扫描 + 站内红点）。

`ReviewPromptAssembler` 三层固定前缀（KV Cache 友好）：静态 System Prompt 字节级不变 → 动态上下文（画像 + 锚定题干 + 带日期时间线 + 滚动摘要）→ 最近 K 轮滑动窗口。供模块 2 复习 Agent 复用。

## 八、前端（Next.js App Router + Tailwind 暖米白主题）

| 改动 | 文件 | 说明 |
|------|------|------|
| 作答面板 | `src/components/problem/AnswerPanel.tsx`（新） | 面试鸭式：先自己答（textarea + 首次输入启动计时）→ 提交 → AI 分析卡（分数块 / 评级徽标 / Markdown 点评 / 命中要点绿 chips / 缺口琥珀 chips / 下次复习时间）。未登录显示登录引导；`onSubmitted` 回调通知父页刷新计数与历史 |
| 历史作答回看 | `src/components/problem/SubmissionHistory.tsx`（新） | 题目页展示**最近 5 次提交**：日期 + 评级徽标 + 耗时 + 点评摘要行，展开看答案原文（whitespace-pre-wrap）与 AI 点评全文（Markdown）。数据源 `cardDetail.submitLogs`（trigger_source=SUBMIT_ANSWER，LIMIT 5） |
| 题目详情页 | `src/app/problems/[id]/page.tsx` | 八股分支插入 AnswerPanel；"标记已学会"改走 `memoryApi.memorized`；**修复死代码**：参考答案按钮原 `setShowAnswer` 改回 `handleToggleAnswer`（复习计数此前从未被触发）；新增 15s 浏览心跳 effect |
| 复习中心 | `src/app/review/page.tsx`（新） | 统计四卡（今日复习/连续天数/累计时长/待复习）+ 今日队列（可展开：手写 SVG 记忆曲线含 90% 目标线 + 最近复习记录）+ GitHub 式热力图（365 天，7 行×周列，纯 div 无图表依赖）+ 每日提醒时间设置 |
| 导航红点 | `src/components/layout/Navbar.tsx` | 新增"复习中心"入口，登录后 60s 轮询 reminder 亮红点 |
| API/类型 | `src/lib/api.ts` `memoryApi` 分组；`src/types/index.ts` | 沿用 axios 封装（裸 token、BaseResponse、json-bigint） |

图表零新依赖：曲线手写 SVG polyline，热力图 CSS grid——不引 echarts/recharts，构建产物不膨胀。

### 8.1 复习计数口径变更（2026-12-14 用户要求）

旧口径"查看一次参考答案 +1"废弃，改为**每提交一次答案计一次**：

- 后端 `QuestionServiceImpl.fillMasteryInfo`：reviewCount 改查 `review_attempt_log` 中 `trigger_source='SUBMIT_ANSWER'` 的条数（批量 `GROUP BY question_id` 一次查完，列表页徽标与详情页同源同口径）
- 删除 `POST /api/question/review/{id}` 端点与前端 `addReviewCount` 调用；查看答案按钮不再计数
- `user_question_mastery.review_count` 列保留历史数据但不再读取（实体注释标废弃）
- 提交成功后前端 `onSubmitted`：计数 +1 + 历史面板 refreshKey +1 即时刷新

**队列口径说明（用户疑问答复）**：今日复习队列是实时查 `next_review_at <= now`，不是夜间批处理也不走 MQ。提交答案时 FSRS 同步算出下次时间（Good≈+3 天），故当天答完队列里没有它——答得好=今天不用再看；Again 则 +6 小时当天回队列。MQ 只负责异步抽取观察事实，与排期无关。

**连带修复的存量 Bug（白名单可选登录态）**：改完口径实测详情 VO 仍 reviewCount=0/mastered=false——根因是 `/api/question/get/vo`、`/api/question/list/page/vo` 在 JwtInterceptor 白名单里，**白名单路由完全不解析 token**，userId 恒 null，个性化字段永远空（也解释了"已学会"按钮刷新后状态丢失的存量现象）。修复：白名单分支增加 `resolveUserIdQuietly()`——带有效 token（签名+Redis 匹配）就注入 userId，缺失/无效静默返回 null 不抛异常，公开浏览不受影响。列表徽标与详情从此对登录用户同源生效。

## 九、API 清单

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | /api/memory/browse/heartbeat | 浏览心跳（弱信号） |
| POST | /api/memory/memorized | 已背诵（中信号，1 天内验证） |
| POST | /api/memory/answer/submit | 提交答案（强信号，AI 分析） |
| GET | /api/memory/review/today | 今日到期队列 |
| GET | /api/memory/card/{questionId} | 卡片 + 30 天曲线 + 最近 10 次流水 |
| GET | /api/memory/stats | 今日数/连续天数/累计时长/近7日趋势 |
| GET | /api/memory/heatmap?days=365 | 热力图 |
| POST | /api/memory/schedule/config | 每日提醒时间 HH:mm |
| GET/POST | /api/memory/reminder、/reminder/ack | 红点查询/清除 |

## 十、验证记录

| 项 | 结果 |
|----|------|
| 后端编译 + FsrsCalculatorTest 7 用例 | ✅ 全绿 |
| 前端 next build | ✅ 通过（.bin shim 缺失，用 node 直调 next CLI） |
| V9 迁移 + 观察索引创建 | ✅ 启动日志确认，三表就位 |
| 信号2 已背诵端到端 | ✅ 建卡 S=3.173、D=5.28、next=+1天（强制验证排期生效） |
| schedule/stats/reminder/card 接口 | ✅ 全部 code=0，曲线点位正确（第1天96.5%、第2天93.3%） |
| 信号3 提交答案（qwen-plus 评分） | ✅ score=75→Good，间隔 3 天，命中/缺口要点完整返回 |
| MQ 抽取落 ES（ADD-only） | ✅ 3 条观察文档，确定性 ID `attemptId#seq`，topic_entity 归一化（HashMap::Hash扰动 等），extracted_flag=1 |
| 前端容器部署 | ✅ next build 通过 + 服务器重建完成 |

**部署踩坑**：
1. `docker compose up -d --build frontend` 会连带重建依赖容器 backend（depends_on），与正在进行的 API 测试相撞产生 502——部署窗口内不要跑接口测试；只动前端时用 `--no-deps`。
2. 前端容器长期 unhealthy（页面却 200）：Next standalone `server.js` 默认绑 `$HOSTNAME`（主机名），loopback 127.0.0.1:3000 ECONNREFUSED，健康检查探针失败。修复：compose frontend 环境加 `HOSTNAME=0.0.0.0`，容器转 healthy。
