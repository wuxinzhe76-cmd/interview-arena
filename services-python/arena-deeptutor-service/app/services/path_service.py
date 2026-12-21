"""定制学习路径编排：Gap 技能按先修关系排序，面试薄弱点反哺补弱清单。"""
from loguru import logger
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from common.errors import BusinessException
from common.llm_client import LlmClient
from common.response import ErrorCode

from ..models import GapReport, LearningPath, LearningPathItem

# 知识点 -> 主题归类（规则降级用）
_TOPIC_RULES = [
    ("Java", ["java", "spring", "jvm", "mybatis", "netty", "多线程", "并发"]),
    ("Python", ["python", "fastapi", "django"]),
    ("AI大模型", ["大模型", "llm", "rag", "agent", "langchain", "langgraph", "prompt", "微调", "lora", "transformer", "pytorch", "mcp", "向量"]),
    ("后端中间件", ["mysql", "redis", "kafka", "rabbitmq", "elasticsearch", "clickhouse", "mongodb", "nacos", "sentinel"]),
    ("云原生", ["docker", "kubernetes", "k8s", "ci/cd", "linux"]),
    ("前端", ["react", "vue", "next.js", "typescript", "node.js"]),
]


def guess_topic(knowledge_point: str) -> str:
    lowered = knowledge_point.lower()
    for topic, keys in _TOPIC_RULES:
        if any(k in lowered for k in keys):
            return topic
    return "通用"


async def _order_items(llm: LlmClient, gap_skills: list[dict]) -> list[dict]:
    """LLM 按先修依赖排序；失败降级为权重降序。"""
    if llm.available and gap_skills:
        try:
            data = await llm.chat_json([
                {"role": "system", "content": (
                    "你是学习路径规划师。把 Gap 技能按先修依赖从基础到进阶排序，只输出 JSON："
                    '{"items":[{"knowledgePoint":"技能名","topic":"主题","reason":"一句话说明为什么先学它"}]}。'
                    "必须包含全部输入技能，不要新增。"
                )},
                {"role": "user", "content": str(gap_skills)},
            ])
            items = [
                {
                    "knowledgePoint": str(i.get("knowledgePoint", "")).strip(),
                    "topic": i.get("topic") or guess_topic(str(i.get("knowledgePoint", ""))),
                    "reason": str(i.get("reason", ""))[:256],
                }
                for i in data.get("items", []) if i.get("knowledgePoint")
            ]
            if items:
                return items
        except (BusinessException, ValueError, TypeError) as exc:
            logger.warning("路径 LLM 排序失败，按权重降级: {}", exc)
    return [
        {
            "knowledgePoint": s["name"],
            "topic": guess_topic(s["name"]),
            "reason": f"JD 高权重要求（weight={s.get('weight', 3)}），{s.get('reason', '')}"[:256],
        }
        for s in gap_skills
    ]


async def generate_path(session: AsyncSession, llm: LlmClient, user_id: int,
                        report: GapReport, job_title: str = "") -> tuple[LearningPath, list[LearningPathItem]]:
    ordered = await _order_items(llm, report.gap_json or [])
    # 旧路径让位（保留历史，不删除）
    old_paths = (await session.execute(
        select(LearningPath).where(LearningPath.user_id == user_id, LearningPath.status == "active")
    )).scalars().all()
    for old in old_paths:
        old.status = "superseded"

    path = LearningPath(
        user_id=user_id, job_id=report.job_id, gap_report_id=report.id,
        title=f"{job_title or '目标岗位'} 补弱学习路径", status="active",
    )
    session.add(path)
    await session.commit()
    await session.refresh(path)

    items = []
    for seq, entry in enumerate(ordered, start=1):
        item = LearningPathItem(
            path_id=path.id, seq=seq, knowledge_point=entry["knowledgePoint"],
            topic=entry["topic"], reason=entry["reason"], status="pending",
        )
        session.add(item)
        items.append(item)
    await session.commit()
    for item in items:
        await session.refresh(item)
    logger.info("学习路径已生成 user={} path={} items={}", user_id, path.id, len(items))
    return path, items


async def append_weak_items(session: AsyncSession, user_id: int, weak_points: list[dict]) -> int:
    """面试报告反哺：把薄弱点追加进当前活跃路径（去重）。"""
    if not weak_points:
        return 0
    path = (await session.execute(
        select(LearningPath)
        .where(LearningPath.user_id == user_id, LearningPath.status == "active")
        .order_by(LearningPath.id.desc())
        .limit(1)
    )).scalar_one_or_none()
    if path is None:
        path = LearningPath(user_id=user_id, title="面试薄弱点补弱清单", status="active")
        session.add(path)
        await session.commit()
        await session.refresh(path)

    existing = (await session.execute(
        select(LearningPathItem).where(LearningPathItem.path_id == path.id)
    )).scalars().all()
    existing_names = {i.knowledge_point.strip().lower() for i in existing}
    max_seq = max((i.seq for i in existing), default=0)
    added = 0
    for wp in weak_points:
        name = str(wp.get("knowledgePoint", "")).strip()
        if not name or name.lower() in existing_names:
            continue
        max_seq += 1
        added += 1
        existing_names.add(name.lower())
        session.add(LearningPathItem(
            path_id=path.id, seq=max_seq, knowledge_point=name, topic=guess_topic(name),
            reason=f"面试薄弱点反哺（得分 {wp.get('score', 'N/A')}）", status="pending",
        ))
    await session.commit()
    logger.info("面试薄弱点补弱清单更新 user={} path={} added={}", user_id, path.id, added)
    return added
