"""服务级单例：路由 / 事件 / LangGraph 节点统一从这里取依赖。"""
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
