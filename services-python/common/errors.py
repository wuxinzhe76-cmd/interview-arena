"""业务异常与全局异常处理：对齐 Java GlobalExceptionHandler（HTTP 200 + 业务错误码）。"""
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from loguru import logger

from .response import ErrorCode, fail, fail_by


class BusinessException(Exception):
    def __init__(self, error: ErrorCode, message: str | None = None):
        self.code = error.code
        self.message = message or error.message
        super().__init__(self.message)


def register_exception_handlers(app: FastAPI) -> None:
    @app.exception_handler(BusinessException)
    async def business_handler(request: Request, exc: BusinessException):
        logger.warning("业务异常 - code: {}, message: {}", exc.code, exc.message)
        return JSONResponse(status_code=200, content=fail(exc.code, exc.message))

    @app.exception_handler(RequestValidationError)
    async def validation_handler(request: Request, exc: RequestValidationError):
        errors = exc.errors()
        message = errors[0].get("msg", "参数校验失败") if errors else "参数校验失败"
        logger.warning("参数校验失败: {}", message)
        return JSONResponse(status_code=200, content=fail(ErrorCode.PARAMS_ERROR.code, message))

    @app.exception_handler(Exception)
    async def system_handler(request: Request, exc: Exception):
        logger.exception("系统异常: {}", exc)
        return JSONResponse(status_code=200, content=fail_by(ErrorCode.SYSTEM_ERROR))
