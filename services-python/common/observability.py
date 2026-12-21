"""跨语言可观测：精简 Span 上报 Kafka arena.observability.traces -> ClickHouse。

只存结构化指标（traceId / 耗时 / 状态 / Token 统计），不存全量日志。
"""
import time
import uuid

from .context import get_trace_id, get_user_id_optional
from .kafka_bus import TOPIC_OBSERVABILITY_TRACES, KafkaBus


class Observability:
    def __init__(self, service_name: str, bus: KafkaBus, enabled: bool = True):
        self.service_name = service_name
        self.bus = bus
        self.enabled = enabled

    async def emit_span(
        self,
        operation: str,
        duration_ms: float,
        status: str = "OK",
        attributes: dict | None = None,
    ) -> None:
        if not self.enabled:
            return
        span = {
            "traceId": get_trace_id(),
            "spanId": uuid.uuid4().hex[:16],
            "service": self.service_name,
            "operation": operation,
            "userId": get_user_id_optional(),
            "startTime": int(time.time() * 1000) - int(duration_ms),
            "durationMs": round(duration_ms, 2),
            "status": status,
            "attributes": attributes or {},
        }
        await self.bus.send(TOPIC_OBSERVABILITY_TRACES, span)
