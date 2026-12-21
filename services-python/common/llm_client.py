"""DashScope LLM 客户端（OpenAI 兼容模式，httpx 直连）。

Chat: qwen-plus；Embedding: text-embedding-v3（1024 维）。
未配置 API Key 时 available=False，调用方走规则降级。
"""
import json
import re

import httpx
from loguru import logger

from .config import CommonSettings
from .errors import BusinessException
from .response import ErrorCode


class LlmClient:
    def __init__(self, settings: CommonSettings):
        self.settings = settings
        self._http = httpx.AsyncClient(
            base_url=settings.llm_base_url,
            headers={"Authorization": f"Bearer {settings.ai_dashscope_api_key}"},
            timeout=httpx.Timeout(120.0, connect=10.0),
        )

    @property
    def available(self) -> bool:
        return bool(self.settings.ai_dashscope_api_key)

    async def close(self) -> None:
        await self._http.aclose()

    async def chat(self, messages: list[dict], temperature: float = 0.3, max_tokens: int = 2048) -> str:
        if not self.available:
            raise BusinessException(ErrorCode.OPERATION_ERROR, "未配置 AI_DASHSCOPE_API_KEY，LLM 不可用")
        try:
            resp = await self._http.post(
                "/chat/completions",
                json={
                    "model": self.settings.llm_model,
                    "messages": messages,
                    "temperature": temperature,
                    "max_tokens": max_tokens,
                },
            )
            resp.raise_for_status()
            return resp.json()["choices"][0]["message"]["content"]
        except BusinessException:
            raise
        except Exception as exc:
            logger.warning("LLM 调用失败: {}", exc)
            raise BusinessException(ErrorCode.OPERATION_ERROR, f"LLM 调用失败: {exc}") from exc

    async def chat_json(self, messages: list[dict], temperature: float = 0.1) -> dict:
        """要求模型输出 JSON 并解析；解析失败抛业务异常，由调用方降级。"""
        content = await self.chat(messages, temperature=temperature)
        return parse_json_loose(content)

    async def chat_stream(self, messages: list[dict], temperature: float = 0.5, max_tokens: int = 2048):
        """SSE 流式生成：逐段 yield 内容增量。"""
        if not self.available:
            raise BusinessException(ErrorCode.OPERATION_ERROR, "未配置 AI_DASHSCOPE_API_KEY，LLM 不可用")
        async with self._http.stream(
            "POST",
            "/chat/completions",
            json={
                "model": self.settings.llm_model,
                "messages": messages,
                "temperature": temperature,
                "max_tokens": max_tokens,
                "stream": True,
            },
        ) as resp:
            resp.raise_for_status()
            async for line in resp.aiter_lines():
                if not line.startswith("data:"):
                    continue
                data = line[5:].strip()
                if data == "[DONE]":
                    break
                try:
                    delta = json.loads(data)["choices"][0]["delta"].get("content")
                except (json.JSONDecodeError, KeyError, IndexError):
                    continue
                if delta:
                    yield delta

    async def embed(self, texts: list[str]) -> list[list[float]]:
        """批量向量化（DashScope 单批上限 10 条）。"""
        if not self.available:
            raise BusinessException(ErrorCode.OPERATION_ERROR, "未配置 AI_DASHSCOPE_API_KEY，Embedding 不可用")
        vectors: list[list[float]] = []
        for i in range(0, len(texts), 10):
            batch = texts[i:i + 10]
            try:
                resp = await self._http.post(
                    "/embeddings",
                    json={
                        "model": self.settings.embedding_model,
                        "input": batch,
                        "dimensions": self.settings.embedding_dims,
                        "encoding_format": "float",
                    },
                )
                resp.raise_for_status()
                data = sorted(resp.json()["data"], key=lambda d: d["index"])
                vectors.extend(item["embedding"] for item in data)
            except Exception as exc:
                logger.warning("Embedding 调用失败: {}", exc)
                raise BusinessException(ErrorCode.OPERATION_ERROR, f"Embedding 调用失败: {exc}") from exc
        return vectors

    async def embed_one_safe(self, text: str) -> list[float] | None:
        """检索场景用：失败返回 None，退化为纯 BM25。"""
        if not self.available or not text:
            return None
        try:
            return (await self.embed([text]))[0]
        except BusinessException:
            return None


def parse_json_loose(content: str) -> dict:
    """剥离 markdown 代码围栏后解析 JSON；再失败则截取首个 {...} 块。"""
    text = content.strip()
    text = re.sub(r"^```(?:json)?\s*", "", text)
    text = re.sub(r"\s*```$", "", text)
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        pass
    start, end = text.find("{"), text.rfind("}")
    if start != -1 and end > start:
        try:
            return json.loads(text[start:end + 1])
        except json.JSONDecodeError:
            pass
    raise BusinessException(ErrorCode.OPERATION_ERROR, "LLM 输出不是合法 JSON")
