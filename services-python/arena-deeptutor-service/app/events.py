"""Kafka 事件消费（闭环两端）：
- arena.job.target.selected  -> 自动 Gap 分析 + 生成学习路径
- arena.interview.report.ready -> 薄弱点反哺补弱清单 + 更新 Gap 报告
"""
from loguru import logger
from sqlalchemy import select

from common.db import Database
from common.llm_client import LlmClient

from .models import GapReport
from .services.gap_service import analyze_gap
from .services.path_service import append_weak_items, generate_path


def make_event_handler(db: Database, llm: LlmClient):
    async def handle_target_selected(payload: dict) -> None:
        user_id = payload.get("userId")
        if not user_id:
            return
        target_payload = {
            "job": {"id": payload.get("jobId"), "title": payload.get("jobTitle", "")},
            "skills": payload.get("skills") or [],
            "resumeSkills": payload.get("resumeSkills") or [],
        }
        async with db.session() as session:
            report = await analyze_gap(session, int(user_id), target_payload)
            await generate_path(session, llm, int(user_id), report, payload.get("jobTitle", ""))
        logger.info("目标岗位触发学习路径更新 user={} job={}", user_id, payload.get("jobId"))

    async def handle_report_ready(payload: dict) -> None:
        user_id = payload.get("userId")
        weak_points = payload.get("weakPoints") or []
        if not user_id or not weak_points:
            return
        async with db.session() as session:
            await append_weak_items(session, int(user_id), weak_points)
            report = (await session.execute(
                select(GapReport)
                .where(GapReport.user_id == int(user_id))
                .order_by(GapReport.id.desc())
                .limit(1)
            )).scalar_one_or_none()
            if report is not None:
                gap = list(report.gap_json or [])
                existing = {str(g.get("name", "")).strip().lower() for g in gap}
                for wp in weak_points:
                    name = str(wp.get("knowledgePoint", "")).strip()
                    if name and name.lower() not in existing:
                        existing.add(name.lower())
                        gap.append({"name": name, "weight": 4, "level": "熟悉", "reason": "面试薄弱点反哺"})
                report.gap_json = gap
                await session.commit()
        logger.info("面试报告反哺补弱清单 user={} weakPoints={}", user_id, len(weak_points))

    async def dispatch(payload: dict) -> None:
        event_type = payload.get("eventType", "")
        if event_type == "job.target.selected":
            await handle_target_selected(payload)
        elif event_type == "interview.report.ready":
            await handle_report_ready(payload)
        else:
            logger.warning("未知事件类型: {}", event_type)

    return dispatch
