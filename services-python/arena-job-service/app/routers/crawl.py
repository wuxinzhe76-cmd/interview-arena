"""采集任务：提交（Redis + ARQ 异步）/ 状态查询。"""
import asyncio

from fastapi import APIRouter, Depends
from loguru import logger
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.response import ErrorCode, ok

from ..models import CrawlTask
from ..runtime import db, es, get_arq_pool, llm
from ..schemas import CrawlSubmitRequest
from ..services.crawl_service import run_crawl_task, validate_public_url

router = APIRouter(prefix="/api/job/crawl", tags=["crawl"])


@router.post("/submit")
async def submit_crawl(body: CrawlSubmitRequest, user_id: int = Depends(require_user),
                       session: AsyncSession = Depends(db.get_session)):
    validate_public_url(body.url)
    task = CrawlTask(user_id=user_id, source=body.source, url=body.url, status="queued")
    session.add(task)
    await session.commit()
    await session.refresh(task)
    try:
        pool = await get_arq_pool()
        await pool.enqueue_job("crawl_job", task.id)
    except Exception as exc:
        # Redis/ARQ 不可用时降级为进程内后台执行（单机 MVP 兜底）
        logger.warning("ARQ 入队失败，降级进程内执行 task={}: {}", task.id, exc)
        asyncio.create_task(run_crawl_task(db, es, llm, task.id))
    return ok({"taskId": task.id, "status": task.status})


@router.get("/{task_id}")
async def get_crawl(task_id: int, user_id: int = Depends(require_user),
                    session: AsyncSession = Depends(db.get_session)):
    task = await session.get(CrawlTask, task_id)
    if task is None or task.user_id != user_id:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "采集任务不存在")
    return ok({
        "taskId": task.id, "source": task.source, "url": task.url, "status": task.status,
        "resultJobId": task.result_job_id, "error": task.error,
        "createTime": task.create_time.isoformat() if task.create_time else None,
    })
