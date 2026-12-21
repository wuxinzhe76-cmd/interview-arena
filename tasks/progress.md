# interview-arena · 开发进度追踪

> 📅 最后更新：2026-12-14（产品方向切换：学习闭环四模块，第一期 = 知识库行为记忆 + 复习 Agent）
> 🎯 唯一规划文档：[`docs/产品演进规划.md`](../docs/产品演进规划.md)（旧 blueprint.md 与迁移计划已删除，勿再参考）

---

## 一、当前定位

AI 原生面试学习闭环产品：学（知识库）→ 记（行为入记忆）→ 复习（Agent + 记忆曲线）→ 测（JD 分析 + 模拟面试）→ 报告反哺。

## 二、已完成（存量资产）

- 题库 CRUD、JWT 鉴权、Sentinel 限流
- 混合 RAG（Milvus + ES BM25 → RRF → gte-rerank）+ 语义缓存（有实现硬伤，见规划文档 §4）
- AI 模拟面试（同步 ReAct 主链路）+ 判题（RabbitMQ）
- 分层记忆（working/episodic/semantic）+ 跨场次画像
- 自研可观测 SDK（Trace/Span → Collector → Kafka → ClickHouse）
- 技术栈：Java 21 + Spring Boot 3.5.15 + Spring AI 1.1.2 + Next.js 14
- 主模型：DashScope qwen-plus（降级 qwen-turbo；MiniMax 已弃用）

## 三、第一期任务（模块 1 + 2）

| 里程碑 | 内容 | 状态 |
|--------|------|------|
| A 数据底座 | P0 Bug 修复（TokenBudget/会话锁/LoopDetector）+ review_item/review_log + 行为信号采集 + due 调度 + 今日复习列表 | ⬜ |
| B 复习会话 | 复习流水线 + LLM 评分 + SM-2 间隔更新 + 全量 log | ⬜ |
| C 可视化提醒 | 记忆曲线/热力图/统计 + 每日定时提醒 | ⬜ |

**动工前待确认**：间隔算法（推荐 SM-2）、提醒渠道（推荐仅站内）、评分方式（推荐规则+LLM 混合）。详见规划文档 §6。

## 四、已知问题清单

见 [`docs/产品演进规划.md`](../docs/产品演进规划.md) §4 与根目录 [`项目出现的问题.md`](../项目出现的问题.md)。