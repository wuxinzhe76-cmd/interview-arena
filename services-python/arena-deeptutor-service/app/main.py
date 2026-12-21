"""arena-deeptutor-service 入口（端口 8002）。

启动：uvicorn app.main:app --host 0.0.0.0 --port 8002
"""
from contextlib import asynccontextmanager

import uvicorn
from loguru import logger

from common.bootstrap import create_app
from common.kafka_bus import TOPIC_INTERVIEW_REPORT_READY, TOPIC_JOB_TARGET_SELECTED
from common.logging_setup import setup_logging

from .config import settings
from .events import make_event_handler
from .models import Base
from .routers import chat, docs, gap, graph, lesson, paths
from .runtime import bus, db, es, llm, nacos, obs
from .services.es_sync import ensure_doc_index


@asynccontextmanager
async def lifespan(app):
    setup_logging(settings.service_name, settings.log_dir, settings.log_level)
    await db.init(Base)
    await ensure_doc_index(es)
    await bus.start()
    bus.start_consumer(
        [TOPIC_JOB_TARGET_SELECTED, TOPIC_INTERVIEW_REPORT_READY],
        settings.service_name,
        make_event_handler(db, llm),
    )
    await nacos.start()
    logger.info("{} 启动完成，端口 {}", settings.service_name, settings.service_port)
    yield
    await nacos.stop()
    await bus.stop()
    await es.close()
    await llm.close()
    await db.close()


app = create_app(settings, lifespan, obs)
app.include_router(docs.router)
app.include_router(graph.router)
app.include_router(gap.router)
app.include_router(paths.router)
app.include_router(lesson.router)
app.include_router(chat.router)

if __name__ == "__main__":
    uvicorn.run("app.main:app", host="0.0.0.0", port=settings.service_port)
