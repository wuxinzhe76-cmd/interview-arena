"""JD Gap 分析：目标岗位技能树 vs 简历技能 + 题库 FSRS 掌握度。"""
import httpx
from loguru import logger
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import get_trace_id
from common.errors import BusinessException
from common.response import ErrorCode

from ..config import settings
from ..models import GapReport


def _norm(name: str) -> str:
    return name.strip().lower().replace(" ", "")


async def fetch_target_payload(user_id: int) -> dict:
    """同步调用 arena-job-service 内部接口，透传可信头。"""
    url = f"{settings.job_service_url}/api/job/internal/target/{user_id}"
    try:
        async with httpx.AsyncClient(timeout=10) as client:
            resp = await client.get(url, headers={
                "X-Trace-Id": get_trace_id(), "X-User-Id": str(user_id),
            })
            resp.raise_for_status()
            body = resp.json()
    except httpx.HTTPError as exc:
        raise BusinessException(ErrorCode.OPERATION_ERROR, f"调用招聘服务失败: {exc}") from exc
    if body.get("code") != 0 or not body.get("data"):
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "请先在招聘服务锁定目标岗位")
    return body["data"]


async def analyze_gap(session: AsyncSession, user_id: int, payload: dict,
                      mastery: dict[str, float] | None = None) -> GapReport:
    """payload: {job:{id,title}, skills:[{name,weight,level}], resumeSkills:[name]}。"""
    jd_skills = payload.get("skills") or []
    resume_skills = payload.get("resumeSkills") or []
    mastered = {_norm(k) for k, v in (mastery or {}).items() if float(v) >= 60}
    covered_set = {_norm(s) for s in resume_skills} | mastered

    covered, gap = [], []
    total_weight, covered_weight = 0, 0
    for skill in jd_skills:
        weight = int(skill.get("weight", 3))
        total_weight += weight
        if _norm(skill.get("name", "")) in covered_set:
            covered.append(skill.get("name"))
            covered_weight += weight
        else:
            gap.append({
                "name": skill.get("name"),
                "weight": weight,
                "level": skill.get("level", "熟悉"),
                "reason": "JD 要求但简历/掌握度未覆盖",
            })
    gap.sort(key=lambda s: s["weight"], reverse=True)
    score = covered_weight / total_weight * 100 if total_weight else 100.0

    job = payload.get("job") or {}
    report = GapReport(
        user_id=user_id, job_id=int(job.get("id") or 0),
        gap_json=gap, covered_json=covered, score=round(score, 2),
    )
    session.add(report)
    await session.commit()
    await session.refresh(report)
    logger.info("Gap 分析完成 user={} job={} score={} gap={}", user_id, report.job_id, score, len(gap))
    return report
