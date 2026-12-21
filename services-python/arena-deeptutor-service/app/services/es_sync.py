"""学习文档分块同步 ES learning_doc（BM25 + 1024 维向量）。"""
from common.es_client import EsClient
from common.llm_client import LlmClient

from ..config import ES_INDEX

TEXT_FIELDS = ["title", "content", "tags"]
EXTRA_MAPPINGS = {
    "topic": {"type": "keyword"},
    "docId": {"type": "long"},
    "chunkId": {"type": "integer"},
}


async def ensure_doc_index(es: EsClient) -> None:
    await es.ensure_index(ES_INDEX, TEXT_FIELDS, EXTRA_MAPPINGS)


def chunk_text(content: str, size: int = 800, overlap: int = 100) -> list[str]:
    """按段落聚合分块（约 800 字，重叠 100 字），保证语义完整。"""
    paragraphs = [p.strip() for p in content.split("\n") if p.strip()]
    chunks: list[str] = []
    buf = ""
    for para in paragraphs:
        if len(buf) + len(para) + 1 <= size:
            buf = f"{buf}\n{para}" if buf else para
        else:
            if buf:
                chunks.append(buf)
            if len(para) <= size:
                buf = para
            else:
                # 超长段落硬切
                start = 0
                while start < len(para):
                    chunks.append(para[start:start + size])
                    start += size - overlap
                buf = ""
    if buf:
        chunks.append(buf)
    return chunks or [content[:size]]


async def sync_doc_chunks(es: EsClient, llm: LlmClient, doc, chunks: list[str]) -> None:
    vectors: list[list[float]] | None = None
    if llm.available:
        try:
            vectors = await llm.embed(chunks)
        except Exception:
            vectors = None
    for i, chunk in enumerate(chunks):
        body = {
            "docId": doc.id,
            "chunkId": i,
            "topic": doc.topic,
            "title": doc.title,
            "content": chunk,
            "tags": doc.tags_json or [],
        }
        if vectors:
            body["vector"] = vectors[i]
        await es.index_doc(ES_INDEX, f"{doc.id}_{i}", body)
