"""互动答疑：RAG 检索开源资料 + LLM SSE 流式输出（网关/Nginx 已关闭缓冲）。"""
import json

from fastapi import APIRouter, Depends
from fastapi.responses import StreamingResponse

from common.context import require_user
from common.errors import BusinessException

from ..config import ES_INDEX
from ..runtime import es, llm
from ..schemas import ChatRequest
from ..services.es_sync import TEXT_FIELDS

router = APIRouter(prefix="/api/tutor", tags=["chat"])


def _sse(payload: dict) -> str:
    return f"data: {json.dumps(payload, ensure_ascii=False)}\n\n"


@router.post("/chat")
async def chat(body: ChatRequest, user_id: int = Depends(require_user)):
    vector = await llm.embed_one_safe(body.question)
    filters = [{"term": {"topic": body.topic}}] if body.topic else None
    hits = await es.hybrid_search(ES_INDEX, body.question, vector, TEXT_FIELDS, size=3, filters=filters)
    context = "\n\n".join(str(h.get("content", ""))[:1200] for h in hits)[:4000]
    messages = [
        {"role": "system", "content": (
            "你是 DeepTutor 学习答疑教练。优先基于开源资料上下文回答，指出实际开发用途与面试考点；"
            "资料不足时凭通用知识回答并说明局限。回答用中文 Markdown。\n\n"
            f"资料上下文：\n{context or '（无检索资料）'}"
        )},
        {"role": "user", "content": body.question},
    ]
    sources = [{"docId": h.get("docId"), "title": h.get("title")} for h in hits]

    async def stream():
        yield _sse({"type": "sources", "sources": sources})
        try:
            async for delta in llm.chat_stream(messages):
                yield _sse({"type": "delta", "content": delta})
        except BusinessException as exc:
            yield _sse({"type": "error", "message": exc.message})
        yield _sse({"type": "done"})

    return StreamingResponse(
        stream(), media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )
