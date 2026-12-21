"""统一响应封装：与 Java arena-common BaseResponse / ErrorCode 完全对齐。

返回结构固定为 {"code": int, "message": str, "data": Any}，code=0 表示成功。
"""
from enum import Enum
from typing import Any


class ErrorCode(Enum):
    SUCCESS = (0, "ok")
    PARAMS_ERROR = (40000, "请求参数错误")
    NOT_LOGIN_ERROR = (40100, "未登录")
    NO_AUTH_ERROR = (40101, "无权限")
    FORBIDDEN_ERROR = (40300, "禁止访问")
    NOT_FOUND_ERROR = (40400, "请求数据不存在")
    SYSTEM_ERROR = (50000, "系统内部异常")
    OPERATION_ERROR = (50001, "操作失败")

    @property
    def code(self) -> int:
        return self.value[0]

    @property
    def message(self) -> str:
        return self.value[1]


def ok(data: Any = None) -> dict:
    return {"code": 0, "message": "ok", "data": data}


def fail(code: int, message: str) -> dict:
    return {"code": code, "message": message, "data": None}


def fail_by(error: ErrorCode, message: str | None = None) -> dict:
    return fail(error.code, message or error.message)
