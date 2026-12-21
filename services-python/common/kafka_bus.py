"""Kafka 总线（aiokafka）：全栈唯一消息总线，跨服务领域事件最终一致性。

Topic 规划与蓝图 4.3 节对齐；Kafka 不可用时降级为告警日志，不阻塞业务。
"""
import asyncio
import json
import uuid
from datetime import datetime, timezone

from aiokafka import AIOKafkaConsumer, AIOKafkaProducer
from loguru import logger

from .config import CommonSettings
from .context import get_trace_id

# 核心领域事件 Topic
TOPIC_JOB_TARGET_SELECTED = "arena.job.target.selected"
TOPIC_TUTOR_KNOWLEDGE_LEARNED = "arena.tutor.knowledge.learned"
TOPIC_INTERVIEW_REPORT_READY = "arena.interview.report.ready"
TOPIC_JUDGE_SUBMIT = "arena.judge.submit"
TOPIC_OBSERVABILITY_TRACES = "arena.observability.traces"


def build_event(event_type: str, user_id: int | None = None, **data) -> dict:
    """统一事件信封：eventId / eventType / occurredAt / traceId / userId + 业务载荷。"""
    return {
        "eventId": uuid.uuid4().hex,
        "eventType": event_type,
        "occurredAt": datetime.now(timezone.utc).isoformat(),
        "traceId": get_trace_id(),
        "userId": user_id,
        **data,
    }


def _decode_value(v: bytes):
    """Kafka 值解码：兼容 Java Spring JsonSerializer 对 String 载荷的二次 JSON 编码。

    Java 侧 KafkaTemplate<String,String> + JsonSerializer 会把字符串再包一层 JSON 字符串，
    首次 json.loads 得到 str 而非 dict，需防御性二次解码。
    """
    obj = json.loads(v.decode("utf-8"))
    if isinstance(obj, str):
        try:
            obj = json.loads(obj)
        except (ValueError, TypeError):
            pass
    return obj


class KafkaBus:
    def __init__(self, settings: CommonSettings):
        self.settings = settings
        self._producer: AIOKafkaProducer | None = None
        self._tasks: list[asyncio.Task] = []
        self._stopped = False

    async def start(self) -> None:
        try:
            self._producer = AIOKafkaProducer(
                bootstrap_servers=self.settings.kafka_bootstrap_servers,
                value_serializer=lambda v: json.dumps(v, ensure_ascii=False).encode("utf-8"),
                acks=1,
                request_timeout_ms=10000,
            )
            await self._producer.start()
            logger.info("Kafka Producer 已连接: {}", self.settings.kafka_bootstrap_servers)
        except Exception as exc:
            self._producer = None
            logger.warning("Kafka 不可用，后台每 10s 重连 Producer: {}", exc)
            self._tasks.append(asyncio.create_task(self._producer_retry_loop()))

    async def _producer_retry_loop(self) -> None:
        """Producer 启动失败后的后台重连（Kafka 容器重建/晚启动场景）。"""
        while not self._stopped and self._producer is None:
            await asyncio.sleep(10)
            try:
                producer = AIOKafkaProducer(
                    bootstrap_servers=self.settings.kafka_bootstrap_servers,
                    value_serializer=lambda v: json.dumps(v, ensure_ascii=False).encode("utf-8"),
                    acks=1,
                    request_timeout_ms=10000,
                )
                await producer.start()
                self._producer = producer
                logger.info("Kafka Producer 重连成功: {}", self.settings.kafka_bootstrap_servers)
                return
            except Exception as exc:
                logger.warning("Kafka Producer 重连失败，10s 后再试: {}", exc)

    async def stop(self) -> None:
        self._stopped = True
        for task in self._tasks:
            task.cancel()
        for task in self._tasks:
            try:
                await task
            except (asyncio.CancelledError, Exception):
                pass
        if self._producer is not None:
            try:
                await self._producer.stop()
            except Exception:
                pass

    async def send(self, topic: str, payload: dict, key: str | None = None) -> bool:
        if self._producer is None:
            logger.warning("Kafka 未连接，丢弃事件 topic={} payload={}", topic, payload)
            return False
        try:
            await self._producer.send_and_wait(
                topic, payload, key=key.encode("utf-8") if key else None
            )
            logger.info("事件已发送 topic={} eventId={}", topic, payload.get("eventId"))
            return True
        except Exception as exc:
            logger.warning("事件发送失败 topic={}: {}", topic, exc)
            return False

    def start_consumer(self, topics: list[str], group_id: str, handler) -> None:
        """后台消费任务：连接失败自动退避重试，单条处理异常不中断消费。"""
        task = asyncio.create_task(self._consume_loop(topics, group_id, handler))
        self._tasks.append(task)

    async def _consume_loop(self, topics: list[str], group_id: str, handler) -> None:
        while not self._stopped:
            consumer = AIOKafkaConsumer(
                *topics,
                bootstrap_servers=self.settings.kafka_bootstrap_servers,
                group_id=group_id,
                auto_offset_reset="latest",
                enable_auto_commit=True,
                value_deserializer=lambda v: _decode_value(v),
            )
            try:
                await consumer.start()
                logger.info("Kafka Consumer 已连接 group={} topics={}", group_id, topics)
                async for msg in consumer:
                    try:
                        await handler(msg.value)
                    except Exception:
                        logger.exception("事件处理失败 topic={} payload={}", msg.topic, msg.value)
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                if self._stopped:
                    break
                logger.warning("Kafka 消费中断，10s 后重试 group={}: {}", group_id, exc)
                await asyncio.sleep(10)
            finally:
                try:
                    await consumer.stop()
                except Exception:
                    pass
