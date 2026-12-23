# 08 - Python 招聘服务（arena-job-service）

> FastAPI + SQLAlchemy 2 异步 + ARQ 的招聘域服务：JD 抽取 / 简历解析 / 目标岗位 / 匹配推荐 / 合规采集。
> 端口 8001，独立逻辑库 db_job（5 表），ES 索引 job_jd，与 Java 共栈 Nacos/Kafka/Redis。

---

## 职责定位

- 求职闭环起点：录入/采集 JD → LLM 抽技能树 → 简历解析 → 匹配打分 → **锁定目标岗位发 Kafka 事件**，同时通过内部接口供 `arena-interview-service` 模式 3 拉取目标岗位上下文。
- 消费面试报告事件，把面试暴露的薄弱点反哺岗位匹配分。
- 验证异构技术栈接入：Python 服务以同名注册 Nacos，网关 `lb://arena-job-service` 无差别路由。

## 关键文件

- `services-python/arena-job-service/app/main.py`（入口 + lifespan 装配）
- `services-python/arena-job-service/app/config.py`（JobSettings：db_job / 8001 / ES_INDEX=job_jd）
- `services-python/arena-job-service/app/models.py`（5 张表 ORM）
- `services-python/arena-job-service/app/routers/jobs.py`、`resumes.py`、`targets.py`、`match.py`、`crawl.py`
- `services-python/arena-job-service/app/services/jd_extract.py`、`match_service.py`、`crawl_service.py`、`es_sync.py`
- `services-python/arena-job-service/app/events.py`（report.ready 消费）
- `services-python/arena-job-service/app/worker.py`（ARQ worker）
- `services-python/arena-job-service/sql/init.sql`、`Dockerfile`、`requirements.txt`
- 公共层：`services-python/common/config.py`、`db.py`、`kafka_bus.py`、`nacos_registry.py`、`es_client.py`、`bootstrap.py`、`llm_client.py`、`logging_setup.py`

## 实现要点

### 1. 数据模型（db_job 5 表，models.py 实测）

| 表 | 关键字段 | 说明 |
|---|---|---|
| job_jd | title/company/city/salary_min/max/jd_text/skills_json/status | status 0=待抽取 1=就绪；skills_json=[{name,level,weight}] |
| user_resume | user_id/raw_text/skills_json/projects_json/education/years_exp | 简历原文 + LLM 解析结构 |
| user_target_job | user_id **unique** / job_id | 每用户一个目标岗位 |
| job_match_result | match_score/gap_json/detail_json | 匹配留痕，detail 含 interviewFeedback |
| crawl_task | url/status(queued...)/result_job_id/error | 采集任务状态机 |

启动时 `Database.init`：先 `CREATE DATABASE IF NOT EXISTS db_job`（utf8mb4），再 `create_all`（与 sql/init.sql 等价）；引擎 aiomysql，pool_size=5 / max_overflow=5 / pool_pre_ping。

### 2. 接口清单（全部 /api/job 前缀）

| 路由文件 | 接口 |
|---|---|
| jobs.py | POST /add（录入+抽取+入ES）、POST /list/page、POST /search（混合检索）、GET /{job_id}、POST /{job_id}/extract（重抽） |
| resumes.py | POST /resume/add、POST /resume/parse（预览不落库）、GET /resume/list、GET /resume/latest |
| targets.py | POST /target/select（发事件）、GET /target/current、GET /internal/target/{user_id}（服务间） |
| match.py | POST /match（单岗匹配）、POST /match/recommend（Top-K 推荐） |
| crawl.py | POST /crawl/submit（ARQ 入队）、GET /crawl/{task_id} |

注册顺序有讲究：`jobs` 的 `/{job_id}` 通配路由**最后注册**，避免吞掉 /target /resume /match /crawl（main.py 注释明示）。

### 3. JD 技能抽取（LLM + 规则双链路）

jd_extract.extract_jd：LLM chat_json 输出 `{"skills":[{name,level:了解|熟悉|精通,weight:1-5}],"experience","education"}`，weight 钳制 1~5；LLM 不可用/解析失败降级 `keyword_skills`——内置 50+ 技能别名词典（Java/Spring Boot/Kafka/RAG/Agent/LangGraph...），按命中次数估权重 `min(5, count)`。简历解析同构（parse_resume），降级时正则抽「N 年」工作经验。

### 4. 匹配打分（match_service.py）

```python
score = result["coverage"] if semantic is None else 0.7 * result["coverage"] + 0.3 * semantic
```

- **技能加权覆盖率**：JD 技能按 weight 加权，简历技能名归一化（strip/lower/去空格）后求覆盖比重 ×100；gap 按权重降序。
- **语义相似度**：JD 与简历各截 2000 字 embedding，cosine ×100（LLM 可用时）。
- 推荐接口：取最新 200 条就绪 JD 逐个算 coverage，排序取 topK（纯规则，不调 LLM，成本可控）。
- 结果落 job_match_result，gap_json 存完整缺口，detail_json 存 coverage/semantic/coveredSkills。

### 5. 目标岗位 = 闭环起点（targets.py）

```python
event = build_event(
    "job.target.selected", user_id,
    jobId=job.id, jobTitle=job.title, company=job.company,
    skills=payload["skills"], resumeSkills=payload["resumeSkills"], jdText=job.jd_text,
)
await bus.send(TOPIC_JOB_TARGET_SELECTED, event, key=str(user_id))
```

事件带全量上下文（JD 技能树 + 简历技能），下游消费方**无需回查**即可响应目标岗位变更；`/internal/target/{user_id}` 供 `arena-interview-service` 模式 3 拉取结构化 JD 与简历技能。

### 6. 合规采集（crawl_service.py + ARQ）

- **SSRF 防护**：validate_public_url 只允许 http(s)，getaddrinfo 解析后拒绝 private/loopback/link_local/reserved IP。
- **robots.txt**：RobotFileParser 校验 UA `ArenaJobBot/1.0`，禁止则拒绝；无 robots 视为允许。
- **限速**：`asyncio.Semaphore(1)` 并发 ≤1，请求间隔 ≥2s；不引 Playwright（4C16G 内存约束）。
- **ARQ + Redis 队列**（零新增中间件）：worker.py `max_jobs=2, job_timeout=300, keep_result=3600`；提交时入队失败**降级进程内 asyncio.create_task 执行**（单机 MVP 兜底）。
- 抓取后 _strip_html 去标签 → LLM 抽结构化 JD → 落 job_jd → 同步 ES。

### 7. 面试反哺（events.py）

消费 `arena.interview.report.ready`：取用户最新匹配记录，weakPoints 中 knowledgePoint 命中 JD 技能名的每个 **-2 分**（下限 0），detail_json 追加 interviewFeedback（reportId/sessionId/overallScore/jdOverlap）。实现「面试表现修正岗位匹配度」。

### 8. 公共层复用（services-python/common）

pydantic-settings 环境变量配置；bootstrap.create_app 统一 Trace 中间件（读网关注入的 X-Trace-Id/X-User-Id）+ 全局异常 + /api/health；KafkaBus（aiokafka，降级日志 + 10s 退避重连）；NacosRegistry（同步 SDK + asyncio.to_thread，5s 心跳，失败自动重注册，退出注销）；EsClient（ik_max_word 优先、standard 回退；BM25+kNN 双路 RRF k=60）；Loguru 本地滚动日志。

## 配置说明

- JobSettings 继承 CommonSettings：service_name=arena-job-service / port 8001 / mysql_database=db_job / ES_INDEX=job_jd。
- 环境变量（compose 注入）：MYSQL_HOST=mysql、REDIS_HOST=redis、ES_HOST=elasticsearch、KAFKA_BOOTSTRAP_SERVERS=agent-insight-kafka:29092、NACOS_SERVER=http://nacos:8848、AI_DASHSCOPE_API_KEY、OBSERVABILITY_ENABLED=false。
- LLM：DashScope OpenAI 兼容 /compatible-mode/v1，qwen-plus + text-embedding-v3(1024)。
- Dockerfile：python:3.11-slim，**构建上下文 services-python 根**（要 COPY common/），pip 阿里云源；CMD uvicorn 8001。ARQ worker 单独进程 `arq app.worker.WorkerSettings`。
- 容器 mem_limit 512m；healthcheck 用 python urllib 探 /api/health。

### 9. 服务装配时序（main.py lifespan）

```python
setup_logging(settings.service_name, settings.log_dir, settings.log_level)
await db.init(Base)                 # 建库 db_job + create_all
await ensure_job_index(es)          # ES job_jd 索引（幂等）
await bus.start()                   # Kafka producer（失败降级日志）
bus.start_consumer(
    [TOPIC_INTERVIEW_REPORT_READY], settings.service_name,
    make_report_handler(db, es, llm),
)
await nacos.start()                 # 注册 + 5s 心跳后台任务
```

关闭顺序反向：nacos.stop（注销）→ bus.stop → close_arq_pool → es/llm/db.close。

### 10. ARQ worker 关键配置（worker.py）

```python
class WorkerSettings:
    functions = [crawl_job]
    on_startup = startup            # 独立建 db/es/llm 连接
    on_shutdown = shutdown
    redis_settings = RedisSettings(host=..., password=..., database=...)
    max_jobs = 2          # 4C16G：采集并发压低
    job_timeout = 300
    keep_result = 3600
```

worker 与 API 是两个进程：API 只 `enqueue_job("crawl_job", task.id)`，抓取/LLM 抽取的重活在 worker 里做，互不抢事件循环。

### 11. ES 同步（es_sync.py）

- 索引 job_jd：TEXT_FIELDS = ["title", "company", "jdText"]，extra mappings：city keyword / jobId long。
- 文档向量：`embed_one_safe(f"{title} {company}\n{jd_text}"[:2000])`，embedding 失败仍可入索引（退化为纯 BM25 可检索）。
- 检索：common EsClient.hybrid_search，BM25 + kNN 双路 → RRF `Σ1/(60+rank)` 融合。

## 面试怎么讲

**Q1：为什么招聘服务用 Python 而不是继续 Java？**
答：技术栈按生态选型。招聘域的后续演进（爬虫、简历解析、LangGraph 学习流）Python 生态最成熟，且与 tutor 共享 common 公共层摊薄成本。异构接入靠三件套拉平：Nacos 同名注册（网关无感路由）、Kafka 统一 JSON 信封（跨语言事件）、X-User-Id 可信头（免实现 JWT）。

**Q2：匹配分为什么 0.7 覆盖率 + 0.3 语义，而不是全交给 LLM 打分？**
答：可解释性与成本。覆盖率是确定性规则，gap 明细能直接驱动学习路径；语义分补充「字面不同但语义相近」的匹配。LLM 整体打分不可复现、贵、无法解释缺口在哪。权重 0.7/0.3 偏向硬技能覆盖，语义只做修正——这是「规则为主、模型为辅」的典型落地。

**Q3：采集的合规与安全做了哪些？**
答：四层：SSRF 校验（解析 IP 拒绝内网/保留地址）、robots.txt 尊重（禁止即拒）、限速（信号量并发 1 + 间隔 2s + 声明式 UA）、异步隔离（ARQ 队列不阻塞 API，超时 300s）。Redis 不可用降级进程内执行保功能可用。这些是爬虫功能的面试加分点，体现工程合规意识。

## 复习检查清单

- [ ] 能默写 db_job 5 表与各自关键字段
- [ ] 能列出五组路由及 /{job_id} 最后注册的原因
- [ ] 记住匹配公式 0.7×加权覆盖 + 0.3×cosine 语义，推荐纯规则
- [ ] 能讲 target/select 事件载荷为什么带全量 skills/resumeSkills
- [ ] 能背采集四层防护（SSRF/robots/限速/ARQ 隔离）与降级路径
- [ ] 知道反哺规则：命中 JD 技能的薄弱点每个 -2 分
