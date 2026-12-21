"""Nacos 注册与心跳（nacos-sdk-python 经典同步 SDK + asyncio 后台心跳）。

Spring Cloud Gateway 按服务名 arena-job-service / arena-deeptutor-service 路由。
Nacos 不可用时仅告警，不影响服务本体启动。
"""
import asyncio
import socket

import nacos
from loguru import logger

from .config import CommonSettings


def _detect_ip() -> str:
    """探测本机出口 IP（不真正发包）。"""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.connect(("8.8.8.8", 80))
            return sock.getsockname()[0]
    except Exception:
        return "127.0.0.1"


class NacosRegistry:
    def __init__(self, settings: CommonSettings):
        self.settings = settings
        self.ip = settings.service_ip or _detect_ip()
        self.port = settings.service_port
        self.service_name = settings.service_name
        self._client: nacos.NacosClient | None = None
        self._registered = False
        self._task: asyncio.Task | None = None
        self._stopped = False

    def _new_client(self) -> nacos.NacosClient:
        return nacos.NacosClient(
            self.settings.nacos_server,
            namespace=self.settings.nacos_namespace or None,
        )

    def _register_sync(self) -> None:
        if self._client is None:
            self._client = self._new_client()
        self._client.add_naming_instance(
            self.service_name,
            self.ip,
            self.port,
            group_name=self.settings.nacos_group,
            metadata={"preserved.register.source": "FastAPI", "preserved.instance.id.generator": "snowflake"},
            ephemeral=True,
        )
        self._registered = True

    def _heartbeat_sync(self) -> None:
        self._client.send_heartbeat(
            self.service_name, self.ip, self.port, group_name=self.settings.nacos_group
        )

    def _deregister_sync(self) -> None:
        self._client.remove_naming_instance(
            self.service_name, self.ip, self.port, group_name=self.settings.nacos_group
        )

    async def start(self) -> None:
        if not self.settings.nacos_enabled:
            logger.info("Nacos 注册已禁用（NACOS_ENABLED=false）")
            return
        try:
            await asyncio.to_thread(self._register_sync)
            logger.info("已注册 Nacos: {} -> {}:{}", self.service_name, self.ip, self.port)
        except Exception as exc:
            logger.warning("Nacos 注册失败（后台持续重试）: {}", exc)
        self._task = asyncio.create_task(self._heartbeat_loop())

    async def _heartbeat_loop(self) -> None:
        while not self._stopped:
            await asyncio.sleep(5)
            try:
                if not self._registered:
                    await asyncio.to_thread(self._register_sync)
                    logger.info("Nacos 重新注册成功: {}", self.service_name)
                else:
                    await asyncio.to_thread(self._heartbeat_sync)
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                self._registered = False
                logger.warning("Nacos 心跳失败，5s 后重试: {}", exc)

    async def stop(self) -> None:
        self._stopped = True
        if self._task is not None:
            self._task.cancel()
            try:
                await self._task
            except (asyncio.CancelledError, Exception):
                pass
        if self._registered and self._client is not None:
            try:
                await asyncio.to_thread(self._deregister_sync)
                logger.info("已从 Nacos 注销: {}", self.service_name)
            except Exception as exc:
                logger.warning("Nacos 注销失败: {}", exc)
