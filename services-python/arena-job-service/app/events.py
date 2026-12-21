"""Kafka 事件消费：arena.interview.report.ready -> 反哺岗位匹配分。"""
from loguru import logger
from sqlalchemy import select

from common.db import Database
from common.es_client import EsClient
from common.llm_client import LlmClient

from .models import JobJd, JobMatchResult
from .services.match_service import _norm


def make_report_handler(db: Database, es: EsClient, llm: LlmClient):
    async def handle_report_ready(payload: dict) -> None:
        user_id = payload.get("userId")
        weak_points = payload.get("weakPoints") or []
        if not user_id:
            return
        async with db.session() as session:
            result = (await session.execute(
                select(JobMatchResult)
                .where(JobMatchResult.user_id == int(user_id))
                .order_by(JobMatchResult.id.desc())
                .limit(1)
            )).scalar_one_or_none()
            if result is None:
                logger.info("用户 {} 无匹配记录，跳过面试反哺", user_id)
                return
            job = await session.get(JobJd, result.job_id)
            jd_skill_names = {_norm(s.get("name", "")) for s in (job.skills_json or [])} if job else set()
            # 面试暴露的薄弱点若命中 JD 技能，则下调匹配分（每个 -2，下限 0）
            overlap = [
                wp for wp in weak_points
                if _norm(str(wp.get("knowledgePoint", ""))) in jd_skill_names
            ]
            detail = dict(result.detail_json or {})
            detail["interviewFeedback"] = {
                "reportId": payload.get("reportId"),
                "sessionId": payload.get("sessionId"),
                "overallScore": payload.get("overallScore"),
                "weakPoints": weak_points,
                "jdOverlap": [wp.get("knowledgePoint") for wp in overlap],
            }
            result.detail_json = detail
            result.match_score = max(0.0, round(result.match_score - 2.0 * len(overlap), 2))
            await session.commit()
        logger.info(
            "面试报告反哺匹配分 user={} score={} overlap={}",
            user_id, result.match_score, len(overlap),
        )

    return handle_report_ready
