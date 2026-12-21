"""目标岗位：锁定（发 Kafka 事件）/ 当前目标 / 内部查询（供面试、DeepTutor 服务）。"""
from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.kafka_bus import TOPIC_JOB_TARGET_SELECTED, build_event
from common.response import ErrorCode, ok

from ..models import JobJd, UserResume, UserTargetJob
from ..runtime import bus, db
from ..schemas import TargetSelectRequest, job_to_vo

router = APIRouter(prefix="/api/job", tags=["target"])


async def _target_payload(session: AsyncSession, user_id: int) -> dict | None:
    target = (await session.execute(
        select(UserTargetJob).where(UserTargetJob.user_id == user_id)
    )).scalar_one_or_none()
    if target is None:
        return None
    job = await session.get(JobJd, target.job_id)
    if job is None or job.is_delete:
        return None
    resume = (await session.execute(
        select(UserResume)
        .where(UserResume.user_id == user_id, UserResume.is_delete == 0)
        .order_by(UserResume.id.desc())
        .limit(1)
    )).scalar_one_or_none()
    return {
        "job": job_to_vo(job),
        "skills": job.skills_json or [],
        "resumeSkills": (resume.skills_json or []) if resume else [],
        "resumeProjects": (resume.projects_json or []) if resume else [],
    }


@router.post("/target/select")
async def select_target(body: TargetSelectRequest, user_id: int = Depends(require_user),
                        session: AsyncSession = Depends(db.get_session)):
    job = await session.get(JobJd, body.jobId)
    if job is None or job.is_delete:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "岗位不存在")
    target = (await session.execute(
        select(UserTargetJob).where(UserTargetJob.user_id == user_id)
    )).scalar_one_or_none()
    if target is None:
        target = UserTargetJob(user_id=user_id, job_id=body.jobId)
        session.add(target)
    else:
        target.job_id = body.jobId
    await session.commit()

    payload = await _target_payload(session, user_id)
    # 闭环起点：通知 DeepTutor 做 Gap 分析与学习路径更新（面试服务也可消费）
    event = build_event(
        "job.target.selected", user_id,
        jobId=job.id, jobTitle=job.title, company=job.company,
        skills=payload["skills"], resumeSkills=payload["resumeSkills"], jdText=job.jd_text,
    )
    await bus.send(TOPIC_JOB_TARGET_SELECTED, event, key=str(user_id))
    return ok({"jobId": job.id, "jobTitle": job.title})


@router.get("/target/current")
async def current_target(user_id: int = Depends(require_user),
                         session: AsyncSession = Depends(db.get_session)):
    return ok(await _target_payload(session, user_id))


@router.get("/internal/target/{user_id}")
async def internal_target(user_id: int, session: AsyncSession = Depends(db.get_session)):
    """服务间内部接口：面试服务模式一 / DeepTutor Gap 分析拉取结构化 JD。"""
    return ok(await _target_payload(session, user_id))
