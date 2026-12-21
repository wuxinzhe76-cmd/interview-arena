"""FastAPI 应用装配：Trace 中间件 + 全局异常 + 健康检查，两个服务共用。"""
import time
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from loguru import logger

from .config import CommonSettings
from .context import new_trace_id, trace_id_var, user_id_var
from .errors import register_exception_handlers
from .observability import Observability
from .response import ok


def create_app(settings: CommonSettings, lifespan, observability: Observability | None = None) -> FastAPI:
    app = FastAPI(title=settings.service_name, lifespan=lifespan)
    register_exception_handlers(app)

    @app.middleware("http")
    async def trace_middleware(request: Request, call_next):
        # 网关已注入可信头；直连调试时兜底生成 TraceId
        trace_id = request.headers.get("X-Trace-Id") or new_trace_id()
        trace_token = trace_id_var.set(trace_id)
        user_token = user_id_var.set(request.headers.get("X-User-Id"))
        start = time.perf_counter()
        try:
            response = await call_next(request)
            duration_ms = (time.perf_counter() - start) * 1000
            response.headers["X-Trace-Id"] = trace_id
            if request.url.path != "/api/health":
                logger.info(
                    "{} {} -> {} {:.1f}ms trace={}",
                    request.method, request.url.path, response.status_code, duration_ms, trace_id,
                )
                if observability is not None:
                    # 注意：必须在 contextvar reset 之前上报，否则 trace_id/user_id 取空
                    await observability.emit_span(
                        f"{request.method} {request.url.path}",
                        duration_ms,
                        status="OK" if response.status_code < 500 else "ERROR",
                    )
            return response
        finally:
            trace_id_var.reset(trace_token)
            user_id_var.reset(user_token)

    @app.get("/api/health")
    async def health():
        return ok({"service": settings.service_name, "status": "UP"})

    return app


@asynccontextmanager
async def empty_lifespan(app: FastAPI):
    yield
