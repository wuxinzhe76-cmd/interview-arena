"""Loguru 日志规范：只写本地滚动文件 + 控制台，不进 ES。

单文件 50MB 轮转，最多保留 10 个（约 500MB 上限），配合轮转约覆盖 7 天。
日志目录必须挂载宿主机磁盘，严禁 tmpfs。
"""
import sys
from pathlib import Path

from loguru import logger


def setup_logging(service_name: str, log_dir: str = "logs", level: str = "INFO") -> None:
    logger.remove()
    logger.add(
        sys.stdout,
        level=level,
        format="{time:YYYY-MM-DD HH:mm:ss.SSS} | {level: <7} | "
        + service_name
        + " | {name}:{line} - {message}",
    )
    Path(log_dir).mkdir(parents=True, exist_ok=True)
    logger.add(
        str(Path(log_dir) / f"{service_name}.log"),
        level=level,
        rotation="50 MB",
        retention=10,  # 50MB x 10 ≈ 500MB 上限
        encoding="utf-8",
        enqueue=True,
        format="{time:YYYY-MM-DD HH:mm:ss.SSS} | {level: <7} | {name}:{line} - {message}",
    )
