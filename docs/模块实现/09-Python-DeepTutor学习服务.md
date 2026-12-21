# 09 - Python DeepTutor 学习服务（arena-deeptutor-service）

> LangGraph 驱动的个性化学习服务：资料库 / 知识图谱 / Gap 分析 / 学习路径 / 互动精讲（补弱循环）/ SSE 答疑。
> 端口 8002，独立逻辑库 db_tutor（8 表），ES 索引 learning_doc，结业发 Kafka 学习闭环事件。

---

## 职责定位

- 求职闭环的「学」环节：消费 `arena.job.target.selected` 自动做 Gap 分析并生成学习路径；消费 `arena.interview.report.ready` 把面试薄弱点追加进补弱清单。
- LangGraph 学习流：检索→大纲→精讲→测验→评估→补弱循环，结业发 `arena.tutor.knowledge.learned`，题库服务据此建 FSRS 复习卡——**学习 → 复习 → 面试**闭环。
- 与 job 服务共享 services-python/common 公共层（配置/DB/Kafka/Nacos/ES/LLM/日志）。

## 关键文件

- `services-python/arena-deeptutor-service/app/main.py`（入口 + 事件消费装配）
- `services-python/arena-deeptutor-service/app/config.py`（TutorSettings：db_tutor / 8002 / lesson_max_rounds=3 / lesson_pass_score=60）
- `services-python/arena-deeptutor-service/app/graph/flow.py`（StateGraph 编排）
- `services-python/arena-deeptutor-service/app/graph/nodes.py`（6 节点实现）
- `services-python/arena-deeptutor-service/app/graph/state.py`（LessonState TypedDict）
- `services-python/arena-deeptutor-service/app/routers/docs.py`、`graph.py`、`gap.py`、`paths.py`、`lesson.py`、`chat.py`
- `services-python/arena-deeptutor-service/app/services/gap_service.py`、`path_service.py`、`doc_service.py`、`es_sync.py`
- `services-python/arena-deeptutor-service/app/events.py`（双事件消费分发）
- `services-python/arena-deeptutor-service/app/models.py`（8 表）、`sql/init.sql`、`Dockerfile`、`requirements.txt`（langgraph>=0.2.0）

## 实现要点

### 1. 数据模型（db_tutor 8 表）

| 表 | 说明 |
|---|---|
| learning_doc | 学习资料：topic/title/content/tags_json/chunk_count（导入分块+向量入 ES） |
| knowledge_node | 知识点：topic/name/description/parent_id（层级） |
| knowledge_edge | 关系边：from_node/to_node/relation（prerequisite 或 related） |
| gap_report | Gap 报告：gap_json/covered_json/score |
| learning_path | 路径：status active/superseded/completed |
| learning_path_item | 条目：seq/knowledge_point/topic/reason/status(pending→learning→learned)/score/learned_at |
| tutor_session | 学习会话：**state_json 持久化整个 LessonState**，rounds/status |
| tutor_message | 会话消息流水（role/content） |

### 2. LangGraph 学习流（flow.py 实测拓扑）

```python
builder.add_conditional_edges(
    START, route_start, {"retrieve_context": "retrieve_context", "evaluate": "evaluate"}
)
builder.add_edge("retrieve_context", "plan_outline")
builder.add_edge("plan_outline", "teach")
builder.add_edge("teach", "quiz")
builder.add_edge("quiz", END)

def route_evaluation(state: LessonState) -> str:
    evaluation = state.get("evaluation") or {}
    if evaluation.get("passed") or state.get("rounds", 0) >= state.get("max_rounds", 3):
        return "finish"
    return "teach"  # 补弱循环：重讲薄弱点 + 换新题

builder.add_conditional_edges("evaluate", route_evaluation, {"finish": "finish", "teach": "teach"})
```

- 首轮（user_answer 空）：START → retrieve_context → plan_outline → teach → quiz → END。
- 答题轮：START → evaluate →（passed 或 rounds≥max_rounds ? finish : teach → quiz）→ END。
- 图**编译一次全局复用**（lesson.py 模块级 `learning_graph = build_learning_graph(es, llm)`），状态由调用方从 tutor_session.state_json 恢复后 ainvoke——**无 checkpointer，用 MySQL JSON 字段自管持久化**。

### 3. 六节点职责（nodes.py）

| 节点 | 做什么 | 降级 |
|---|---|---|
| retrieve_context | ES hybrid_search learning_doc（Top-3，topic filter），每篇截 1500 字 | ES 失败返回空 docs |
| plan_outline | LLM 生成 4-6 节大纲 | DEFAULT_OUTLINE：概念与定位/核心原理/实际开发中的应用/常见误区与面试考点 |
| teach | 基于资料按大纲讲 800-1500 字 Markdown；**补弱轮注入上轮 weakPoints 强制重点讲透** | 资料拼接模式 |
| quiz | 出 1 道简答题 {question, referenceAnswer, keyPoints} | 默认题（讲原理+实战） |
| evaluate | LLM 评分 0-100 + feedback + weakPoints，`passed = score >= 60`；rounds+1 | 关键词命中率给分 |
| finish | completed=True | - |

LessonState（TypedDict）：user_id/session_id/knowledge_point/topic/docs/outline/lesson/quiz/user_answer/evaluation/rounds/max_rounds/completed。

### 4. 会话接口与防泄露（lesson.py）

- POST /api/tutor/lesson/start：pathItemId（校验路径属主，条目置 learning）或 knowledgePoint 二选一；建 TutorSession → ainvoke → state_json 落库 → 返回 outline/lesson/quiz。
- POST /lesson/answer：恢复 state 注入 user_answer → ainvoke；completed 时条目置 learned + 记分，**全部条目学完则路径置 completed**；未结业返回 nextLesson/nextQuiz 继续循环。
- GET /lesson/{session_id}：会话详情 + 消息流水。
- **防答案泄露**：`_quiz_vo` 只下发 question，referenceAnswer/keyPoints 留在服务端 state_json。

### 5. 结业闭环事件

```python
event = build_event(
    "tutor.knowledge.learned", user_id,
    knowledgePoint=tutor.knowledge_point, topic=tutor.topic,
    pathId=path_id, itemId=tutor.path_item_id, sessionId=tutor.id,
    score=evaluation.get("score"), relatedTags=[tutor.topic, tutor.knowledge_point],
)
await bus.send(TOPIC_TUTOR_KNOWLEDGE_LEARNED, event, key=str(user_id))
```

题库服务 TutorLearnedConsumer 消费：按 topic/knowledgePoint/relatedTags 标题匹配题目（每词 LIMIT 3）→ markMemorized 建 FSRS 卡（首次验证 1 天内）。

### 6. Gap 分析与路径生成（events.py + services）

- 消费 target.selected：`analyze_gap`（JD 技能加权覆盖，简历技能 ∪ 掌握度≥60 视为已覆盖，gap 按 weight 降序）→ `generate_path`（LLM 按先修依赖排序，降级权重降序 + guess_topic 规则归类；**旧 active 路径置 superseded 保留历史**）。
- 消费 report.ready（按 eventType 分发）：`append_weak_items` 去重追加薄弱点进活跃路径（无路径则建「面试薄弱点补弱清单」），并把薄弱点写回最新 GapReport（weight=4, reason=面试薄弱点反哺）。
- 手动接口：POST /gap/analyze（httpx 调 job 服务 /api/job/internal/target/{user_id} 拉 JD，透传 X-Trace-Id/X-User-Id）、GET /gap/latest、POST /path/generate、GET /path/current。

### 7. 资料 / 图谱 / 答疑

- docs：POST /doc/add（分块 + 向量入 ES learning_doc）、POST /doc/search（混合检索）、GET /doc/{doc_id}。
- graph：POST /graph/build 从文档 LLM 抽 nodes/edges（≤20 节点，prerequisite/related），失败降级标签链；节点按 topic+name 幂等 upsert、边去重；GET /graph/{topic} 返回图结构。
- chat：POST /api/tutor/chat **RAG + SSE 流式**——先推 sources 事件，再逐 delta 推送，最后 done；响应头 `X-Accel-Buffering: no` 配合 Nginx/网关不缓冲。

## 配置说明

- TutorSettings：db_tutor / 8002 / job_service_url=http://localhost:8001（容器内应覆盖为服务地址）/ lesson_max_rounds=3 / lesson_pass_score=60 / ES_INDEX=learning_doc。
- 消费两个 topic：`[TOPIC_JOB_TARGET_SELECTED, TOPIC_INTERVIEW_REPORT_READY]`，group=arena-deeptutor-service，dispatch 按 eventType 分发。
- requirements：fastapi/uvicorn/pydantic-settings/SQLAlchemy[asyncio]+aiomysql/aiokafka/nacos-sdk-python(<2.0)/elasticsearch[async] 8.x/httpx/loguru/**langgraph>=0.2.0**。
- Dockerfile 同 job：上下文 services-python 根、pip 阿里云源、uvicorn 8002；容器 512m。

### 8. LessonState 定义（graph/state.py 原文）

```python
class LessonState(TypedDict, total=False):
    user_id: int
    session_id: str
    knowledge_point: str
    topic: str
    docs: list[str]            # ES 检索到的开源资料上下文
    outline: list[str]         # 精讲大纲
    lesson: str                # 精讲正文（Markdown）
    quiz: dict                 # {question, referenceAnswer, keyPoints}
    user_answer: str | None    # 为空 -> 生成精讲；非空 -> 评估答案
    evaluation: dict | None    # {score, passed, feedback, weakPoints}
    rounds: int                # 已评估轮数
    max_rounds: int            # 补弱循环上限（防死循环）
    completed: bool
```

### 9. 答题轮恢复执行（lesson.py answer 核心步骤）

```
1. session.get(TutorSession, sessionId) + 属主校验；completed 拒绝再答
2. state = dict(tutor.state_json)；state["user_answer"] = body.answer
3. result = await learning_graph.ainvoke(state)   # 从 evaluate 入口跑
4. tutor.state_json = result；rounds 同步
5. completed：条目 learned + score + learned_at；全部学完 → path completed；发 learned 事件
   未结业：追加 nextLesson/nextQuiz 消息，继续补弱循环
6. commit（会话状态与消息流水同事务）
```

### 10. 评估降级规则（nodes.evaluate）

LLM 失败时按得分关键词命中率给分：`score = hit / len(keyPoints) * 100`；无关键词时回答 ≥50 字给 60 否则 30。保证「评估→补弱」流程在 LLM 不可用时依然可跑通，这是全节点的统一设计原则（每个节点都有规则降级）。

## 面试怎么讲

**Q1：LangGraph 在这里解决什么问题？和手写 if-else 流程差在哪？**
答：学习流有条件分支和循环（评估不过→重讲→再测），LangGraph 用 StateGraph + conditional_edges 把拓扑显式声明，状态是 TypedDict 单一事实源，节点是纯函数（state in → partial state out）。相比 if-else：拓扑可视化/可测试、节点可独立降级、循环上限在路由函数里一目了然（rounds≥3 强制 finish 防死循环烧 Token）。

**Q2：会话状态为什么存 MySQL JSON 而不是用 LangGraph checkpointer？**
答：MVP 取舍。state_json 一个字段搞定持久化，恢复时 dict(state_json) 注入 user_answer 再 ainvoke，语义等价于「从断点续跑」；业务表（tutor_session/rounds/status）本来就要落库，复用同一事务。checkpointer（如 Postgres saver）适合长时多轮图执行与时间旅行调试，我们的图每次只跑一段（首轮到 quiz 停、答题轮到 finish/quiz 停），自管状态更简单可控。

**Q3：学习闭环怎么跨三个服务串起来？**
答：纯事件驱动：job 锁定目标发 target.selected → tutor 自动生成 Gap+路径；学员结业发 knowledge.learned → 题库建 FSRS 卡（1 天内验证）；面试结束发 report.ready → tutor 追加补弱、job 下调匹配分。各服务只依赖事件契约不互相同步调用（除手动 Gap 分析拉 JD），任何一环宕机不影响其他环，Kafka 持久化保证补投。

## 复习检查清单

- [ ] 能画出 LangGraph 拓扑（首轮四节点 / 答题轮 evaluate 分支补弱循环）
- [ ] 记住 60 分及格 / 最多 3 轮 / 图编译一次复用 / state_json 持久化
- [ ] 能背 8 表名与 path_item 状态流转 pending→learning→learned
- [ ] 能讲 _quiz_vo 防泄露与 teach 节点补弱 focus 注入
- [ ] 能复述结业事件载荷与题库侧建卡口径
- [ ] 知道双事件消费分发（target.selected / report.ready）各自副作用
