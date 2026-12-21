"""跨语言可观测：精简 Span 上报 Kafka arena.observability.traces -> Collector -> ClickHouse。

只存结构化指标（trace_id / 耗时 / 状态 / Token 统计），不存全量日志。
字段口径与 Agent-Insight Collector 的 parse_trace 完全对齐（蛇形命名 + ISO 时间），
与 Java SDK（AsyncBatchUploader /api/v1/collect）同表同链路。
"""
import time
import uuid
from datetime import datetime, timezone

from .context import get_trace_id, get_user_id_optional
from .kafka_bus import TOPIC_OBSERVABILITY_TRACES, KafkaBus


def _iso(ms: int) -> str:
    return datetime.fromtimestamp(ms / 1000, tz=timezone.utc).isoformat()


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
        now_ms = int(time.time() * 1000)
        start_ms = now_ms - int(duration_ms)
        attrs = dict(attributes or {})
        attrs.setdefault("service", self.service_name)
        attrs.setdefault("status", status)
        attrs.setdefault("duration_ms", round(duration_ms, 2))
        user_id = get_user_id_optional()
        if user_id is not None:
            attrs.setdefault("user_id", user_id)
        span = {
            "span_type": "trace",
            "trace_id": get_trace_id(),
            "span_id": uuid.uuid4().hex[:16],
            "parent_span_id": "",
            "name": operation,
            "start_time": _iso(start_ms),
            "end_time": _iso(now_ms),
            "attributes": attrs,
        }
        await self.bus.send(TOPIC_OBSERVABILITY_TRACES, span)
