"""可信上下文：网关校验 JWT 后注入 X-User-Id / X-User-Roles / X-Trace-Id。

Python 服务直接信任 X-User-Id（外部伪造头已在网关剥离），不做重复鉴权。
"""
import uuid
from contextvars import ContextVar

from fastapi import Request

from .errors import BusinessException
from .response import ErrorCode

user_id_var: ContextVar[str | None] = ContextVar("user_id", default=None)
trace_id_var: ContextVar[str | None] = ContextVar("trace_id", default=None)


def new_trace_id() -> str:
    return uuid.uuid4().hex


def get_trace_id() -> str:
    return trace_id_var.get() or ""


def get_user_id_optional() -> int | None:
    raw = user_id_var.get()
    if raw and raw.isdigit():
        return int(raw)
    return None


def require_user(request: Request) -> int:
    """登录态依赖：从可信头取 userId，缺失即 40100。"""
    raw = request.headers.get("X-User-Id") or user_id_var.get()
    if not raw or not raw.isdigit():
        raise BusinessException(ErrorCode.NOT_LOGIN_ERROR)
    return int(raw)
