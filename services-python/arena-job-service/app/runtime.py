"""服务级单例：路由 / 事件 / worker 统一从这里取依赖。"""
from arq.connections import RedisSettings, create_pool

from common.db import Database
from common.es_client import EsClient
from common.kafka_bus import KafkaBus
from common.llm_client import LlmClient
from common.nacos_registry import NacosRegistry
from common.observability import Observability

from .config import settings

db = Database(settings)
es = EsClient(settings)
llm = LlmClient(settings)
bus = KafkaBus(settings)
nacos = NacosRegistry(settings)
obs = Observability(settings.service_name, bus, settings.observability_enabled)

_arq_pool = None


def redis_settings() -> RedisSettings:
    return RedisSettings(
        host=settings.redis_host,
        port=settings.redis_port,
        password=settings.redis_password or None,
        database=settings.redis_db,
    )


async def get_arq_pool():
    """API 进程侧的 ARQ 连接池（懒加载，Redis 不可用时由调用方降级）。"""
    global _arq_pool
    if _arq_pool is None:
        _arq_pool = await create_pool(redis_settings())
    return _arq_pool


async def close_arq_pool() -> None:
    global _arq_pool
    if _arq_pool is not None:
        await _arq_pool.close()
        _arq_pool = None
