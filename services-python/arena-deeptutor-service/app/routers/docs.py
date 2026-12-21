"""学习资料：导入（分块 + 向量入 ES）/ 混合检索 / 详情。"""
from fastapi import APIRouter, Depends
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.response import ErrorCode, ok

from ..config import ES_INDEX
from ..models import LearningDoc
from ..runtime import db, es, llm
from ..schemas import DocAddRequest, DocSearchRequest, doc_to_vo
from ..services.doc_service import add_doc
from ..services.es_sync import TEXT_FIELDS

router = APIRouter(prefix="/api/tutor/doc", tags=["doc"])


@router.post("/add")
async def add(body: DocAddRequest, user_id: int = Depends(require_user),
              session: AsyncSession = Depends(db.get_session)):
    doc = await add_doc(session, es, llm, body)
    return ok(doc_to_vo(doc))


@router.post("/search")
async def search(body: DocSearchRequest):
    vector = await llm.embed_one_safe(body.keyword)
    filters = [{"term": {"topic": body.topic}}] if body.topic else None
    hits = await es.hybrid_search(ES_INDEX, body.keyword, vector, TEXT_FIELDS, size=body.size, filters=filters)
    return ok({"records": hits, "total": len(hits)})


@router.get("/{doc_id}")
async def get_doc(doc_id: int, session: AsyncSession = Depends(db.get_session)):
    doc = await session.get(LearningDoc, doc_id)
    if doc is None or doc.is_delete:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "学习文档不存在")
    return ok(doc_to_vo(doc))
