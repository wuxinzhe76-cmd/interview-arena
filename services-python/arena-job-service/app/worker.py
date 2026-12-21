"""ARQ worker 入口：Redis 轻量采集队列（零新增中间件）。

启动：arq app.worker.WorkerSettings
"""
from arq.connections import RedisSettings

from common.db import Database
from common.es_client import EsClient
from common.llm_client import LlmClient

from .config import settings
from .models import Base
from .services.crawl_service import run_crawl_task


async def startup(ctx: dict) -> None:
    ctx["db"] = Database(settings)
    await ctx["db"].init(Base)
    ctx["es"] = EsClient(settings)
    ctx["llm"] = LlmClient(settings)


async def shutdown(ctx: dict) -> None:
    await ctx["es"].close()
    await ctx["llm"].close()
    await ctx["db"].close()


async def crawl_job(ctx: dict, task_id: int) -> None:
    await run_crawl_task(ctx["db"], ctx["es"], ctx["llm"], task_id)


class WorkerSettings:
    functions = [crawl_job]
    on_startup = startup
    on_shutdown = shutdown
    redis_settings = RedisSettings(
        host=settings.redis_host,
        port=settings.redis_port,
        password=settings.redis_password or None,
        database=settings.redis_db,
    )
    max_jobs = 2          # 4C16G：采集并发压低
    job_timeout = 300
    keep_result = 3600
