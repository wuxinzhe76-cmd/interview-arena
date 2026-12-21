"""用户简历：提交解析 / 预览解析 / 列表 / 最新。"""
from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.response import ErrorCode, ok

from ..models import UserResume
from ..runtime import db, llm
from ..schemas import ResumeAddRequest, resume_to_vo
from ..services.jd_extract import parse_resume

router = APIRouter(prefix="/api/job/resume", tags=["resume"])


async def _latest_resume(session: AsyncSession, user_id: int) -> UserResume:
    resume = (await session.execute(
        select(UserResume)
        .where(UserResume.user_id == user_id, UserResume.is_delete == 0)
        .order_by(UserResume.id.desc())
        .limit(1)
    )).scalar_one_or_none()
    if resume is None:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "请先提交简历")
    return resume


@router.post("/add")
async def add_resume(body: ResumeAddRequest, user_id: int = Depends(require_user),
                     session: AsyncSession = Depends(db.get_session)):
    parsed = await parse_resume(llm, body.rawText)
    resume = UserResume(
        user_id=user_id, name=body.name or "默认简历", raw_text=body.rawText,
        skills_json=parsed["skills"], projects_json=parsed["projects"],
        education=parsed["education"], years_exp=parsed["yearsExp"],
    )
    session.add(resume)
    await session.commit()
    await session.refresh(resume)
    return ok(resume_to_vo(resume))


@router.post("/parse")
async def preview_parse(body: ResumeAddRequest, user_id: int = Depends(require_user)):
    return ok(await parse_resume(llm, body.rawText))


@router.get("/list")
async def list_resumes(user_id: int = Depends(require_user),
                       session: AsyncSession = Depends(db.get_session)):
    rows = (await session.execute(
        select(UserResume)
        .where(UserResume.user_id == user_id, UserResume.is_delete == 0)
        .order_by(UserResume.id.desc())
    )).scalars().all()
    return ok([resume_to_vo(r) for r in rows])


@router.get("/latest")
async def latest_resume(user_id: int = Depends(require_user),
                        session: AsyncSession = Depends(db.get_session)):
    return ok(resume_to_vo(await _latest_resume(session, user_id)))
