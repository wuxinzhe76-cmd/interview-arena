"""文档入库：MySQL 元数据 + 分块向量入 ES。"""
from sqlalchemy.ext.asyncio import AsyncSession

from common.es_client import EsClient
from common.llm_client import LlmClient

from ..models import LearningDoc
from ..schemas import DocAddRequest
from .es_sync import chunk_text, sync_doc_chunks


async def add_doc(session: AsyncSession, es: EsClient, llm: LlmClient, body: DocAddRequest) -> LearningDoc:
    chunks = chunk_text(body.content)
    doc = LearningDoc(
        topic=body.topic, title=body.title, source_url=body.sourceUrl,
        content=body.content, tags_json=body.tags, chunk_count=len(chunks),
    )
    session.add(doc)
    await session.commit()
    await session.refresh(doc)
    await sync_doc_chunks(es, llm, doc, chunks)
    return doc
