"""arena-job-service 入口（端口 8001）。

启动：uvicorn app.main:app --host 0.0.0.0 --port 8001
采集 worker：arq app.worker.WorkerSettings
"""
from contextlib import asynccontextmanager

import uvicorn
from loguru import logger

from common.bootstrap import create_app
from common.kafka_bus import TOPIC_INTERVIEW_REPORT_READY
from common.logging_setup import setup_logging

from .config import settings
from .events import make_report_handler
from .models import Base
from .routers import crawl, jobs, match, resumes, targets
from .runtime import bus, close_arq_pool, db, es, llm, nacos, obs
from .services.es_sync import ensure_job_index


@asynccontextmanager
async def lifespan(app):
    setup_logging(settings.service_name, settings.log_dir, settings.log_level)
    await db.init(Base)
    await ensure_job_index(es)
    await bus.start()
    bus.start_consumer(
        [TOPIC_INTERVIEW_REPORT_READY], settings.service_name,
        make_report_handler(db, es, llm),
    )
    await nacos.start()
    logger.info("{} 启动完成，端口 {}", settings.service_name, settings.service_port)
    yield
    await nacos.stop()
    await bus.stop()
    await close_arq_pool()
    await es.close()
    await llm.close()
    await db.close()


app = create_app(settings, lifespan, obs)
# 注意：jobs 的 /{job_id} 通配路由必须最后注册，避免吞掉 /target /resume /match /crawl
app.include_router(targets.router)
app.include_router(resumes.router)
app.include_router(match.router)
app.include_router(crawl.router)
app.include_router(jobs.router)

if __name__ == "__main__":
    uvicorn.run("app.main:app", host="0.0.0.0", port=settings.service_port)
