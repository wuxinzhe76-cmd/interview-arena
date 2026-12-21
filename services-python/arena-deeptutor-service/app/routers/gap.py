"""JD Gap 分析：手动触发 / 最新报告。"""
from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.response import ErrorCode, ok

from ..models import GapReport
from ..runtime import db
from ..schemas import GapAnalyzeRequest, gap_to_vo
from ..services.gap_service import analyze_gap, fetch_target_payload

router = APIRouter(prefix="/api/tutor/gap", tags=["gap"])


@router.post("/analyze")
async def analyze(body: GapAnalyzeRequest, user_id: int = Depends(require_user),
                  session: AsyncSession = Depends(db.get_session)):
    payload = await fetch_target_payload(user_id)
    report = await analyze_gap(session, user_id, payload, body.mastery)
    return ok(gap_to_vo(report))


@router.get("/latest")
async def latest(user_id: int = Depends(require_user),
                 session: AsyncSession = Depends(db.get_session)):
    report = (await session.execute(
        select(GapReport).where(GapReport.user_id == user_id).order_by(GapReport.id.desc()).limit(1)
    )).scalar_one_or_none()
    if report is None:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "暂无 Gap 报告，请先锁定目标岗位")
    return ok(gap_to_vo(report))
