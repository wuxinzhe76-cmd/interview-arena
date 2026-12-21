"""简历-JD 匹配与岗位推荐排序。"""
from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.response import ErrorCode, ok

from ..models import JobJd, JobMatchResult, UserResume
from ..runtime import db, llm
from ..schemas import MatchRequest, RecommendRequest
from ..services.match_service import compute_match, skill_coverage

router = APIRouter(prefix="/api/job/match", tags=["match"])


async def _get_resume(session: AsyncSession, user_id: int, resume_id: int | None) -> UserResume:
    if resume_id is not None:
        resume = await session.get(UserResume, resume_id)
        if resume is None or resume.user_id != user_id or resume.is_delete:
            raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "简历不存在")
        return resume
    resume = (await session.execute(
        select(UserResume)
        .where(UserResume.user_id == user_id, UserResume.is_delete == 0)
        .order_by(UserResume.id.desc())
        .limit(1)
    )).scalar_one_or_none()
    if resume is None:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "请先提交简历")
    return resume


@router.post("")
async def match(body: MatchRequest, user_id: int = Depends(require_user),
                session: AsyncSession = Depends(db.get_session)):
    job = await session.get(JobJd, body.jobId)
    if job is None or job.is_delete:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "岗位不存在")
    resume = await _get_resume(session, user_id, body.resumeId)
    result = await compute_match(
        llm, job.skills_json or [], resume.skills_json or [], job.jd_text, resume.raw_text
    )
    record = JobMatchResult(
        user_id=user_id, resume_id=resume.id, job_id=job.id,
        match_score=result["matchScore"], gap_json=result["gapSkills"],
        detail_json={
            "coverageScore": result["coverageScore"],
            "semanticScore": result["semanticScore"],
            "coveredSkills": result["coveredSkills"],
        },
    )
    session.add(record)
    await session.commit()
    return ok({"resultId": record.id, "jobId": job.id, "resumeId": resume.id, **result})


@router.post("/recommend")
async def recommend(body: RecommendRequest, user_id: int = Depends(require_user),
                    session: AsyncSession = Depends(db.get_session)):
    resume = await _get_resume(session, user_id, body.resumeId)
    jobs = (await session.execute(
        select(JobJd)
        .where(JobJd.is_delete == 0, JobJd.status == 1)
        .order_by(JobJd.id.desc())
        .limit(200)
    )).scalars().all()
    ranked = []
    for job in jobs:
        coverage = skill_coverage(job.skills_json or [], resume.skills_json or [])
        ranked.append({
            "jobId": job.id, "title": job.title, "company": job.company, "city": job.city,
            "salaryMin": job.salary_min, "salaryMax": job.salary_max,
            "matchScore": round(coverage["coverage"], 2),
            "gapSkills": coverage["gap"][:5],
        })
    ranked.sort(key=lambda r: r["matchScore"], reverse=True)
    return ok({"resumeId": resume.id, "records": ranked[:body.topK]})
