"""学习路径：生成（基于 Gap）/ 当前路径与进度。"""
from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.response import ErrorCode, ok

from ..models import GapReport, LearningPath, LearningPathItem
from ..runtime import db, llm
from ..schemas import PathGenerateRequest, path_to_vo
from ..services.path_service import generate_path

router = APIRouter(prefix="/api/tutor/path", tags=["path"])


async def _items(session: AsyncSession, path_id: int) -> list[LearningPathItem]:
    return list((await session.execute(
        select(LearningPathItem)
        .where(LearningPathItem.path_id == path_id)
        .order_by(LearningPathItem.seq)
    )).scalars().all())


@router.post("/generate")
async def generate(body: PathGenerateRequest, user_id: int = Depends(require_user),
                   session: AsyncSession = Depends(db.get_session)):
    if body.gapReportId is not None:
        report = await session.get(GapReport, body.gapReportId)
        if report is None or report.user_id != user_id:
            raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "Gap 报告不存在")
    else:
        report = (await session.execute(
            select(GapReport).where(GapReport.user_id == user_id).order_by(GapReport.id.desc()).limit(1)
        )).scalar_one_or_none()
        if report is None:
            raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "请先做 Gap 分析")
    path, items = await generate_path(session, llm, user_id, report)
    return ok(path_to_vo(path, items))


@router.get("/current")
async def current(user_id: int = Depends(require_user),
                  session: AsyncSession = Depends(db.get_session)):
    path = (await session.execute(
        select(LearningPath)
        .where(LearningPath.user_id == user_id, LearningPath.status == "active")
        .order_by(LearningPath.id.desc())
        .limit(1)
    )).scalar_one_or_none()
    if path is None:
        return ok(None)
    return ok(path_to_vo(path, await _items(session, path.id)))
