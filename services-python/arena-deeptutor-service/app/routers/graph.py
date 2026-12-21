"""知识图谱：从学习文档抽取节点/边（LLM，降级标签链）/ 按主题查询。"""
from fastapi import APIRouter, Depends
from loguru import logger
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.response import ErrorCode, ok

from ..models import KnowledgeEdge, KnowledgeNode, LearningDoc
from ..runtime import db, llm
from ..schemas import GraphBuildRequest

router = APIRouter(prefix="/api/tutor/graph", tags=["graph"])


async def _extract_graph(doc) -> dict:
    if llm.available:
        try:
            return await llm.chat_json([
                {"role": "system", "content": (
                    "你是知识图谱抽取引擎。从学习文档中抽取知识点与关系，只输出 JSON："
                    '{"nodes":[{"name":"知识点","description":"一句话描述","parent":"父知识点名或空"}],'
                    '"edges":[{"from":"知识点A","to":"知识点B","relation":"prerequisite或related"}]}。'
                    "prerequisite 表示学 B 前必须先学 A。节点不超过 20 个。"
                )},
                {"role": "user", "content": doc.content[:6000]},
            ])
        except (BusinessException, ValueError, TypeError) as exc:
            logger.warning("图谱 LLM 抽取失败，走标签降级: {}", exc)
    names = (doc.tags_json or []) or [doc.title]
    return {
        "nodes": [{"name": n, "description": "", "parent": ""} for n in names],
        "edges": [
            {"from": names[i], "to": names[i + 1], "relation": "prerequisite"}
            for i in range(len(names) - 1)
        ],
    }


@router.post("/build")
async def build_graph(body: GraphBuildRequest, user_id: int = Depends(require_user),
                      session: AsyncSession = Depends(db.get_session)):
    doc = await session.get(LearningDoc, body.docId)
    if doc is None or doc.is_delete:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "学习文档不存在")
    data = await _extract_graph(doc)

    name_to_id: dict[str, int] = {}
    for node in data.get("nodes", []):
        name = str(node.get("name", "")).strip()[:128]
        if not name:
            continue
        existing = (await session.execute(
            select(KnowledgeNode).where(KnowledgeNode.topic == doc.topic, KnowledgeNode.name == name)
        )).scalar_one_or_none()
        if existing is None:
            existing = KnowledgeNode(topic=doc.topic, name=name, description=node.get("description"))
            session.add(existing)
            await session.flush()
        elif node.get("description"):
            existing.description = node["description"]
        name_to_id[name] = existing.id
    # 父子层级
    for node in data.get("nodes", []):
        name, parent = str(node.get("name", "")).strip(), str(node.get("parent", "") or "").strip()
        if name in name_to_id and parent in name_to_id:
            child = await session.get(KnowledgeNode, name_to_id[name])
            child.parent_id = name_to_id[parent]

    edge_count = 0
    for edge in data.get("edges", []):
        src, dst = str(edge.get("from", "")).strip(), str(edge.get("to", "")).strip()
        if src not in name_to_id or dst not in name_to_id or src == dst:
            continue
        relation = edge.get("relation") if edge.get("relation") in ("prerequisite", "related") else "related"
        dup = (await session.execute(
            select(KnowledgeEdge).where(
                KnowledgeEdge.topic == doc.topic,
                KnowledgeEdge.from_node == name_to_id[src],
                KnowledgeEdge.to_node == name_to_id[dst],
            )
        )).scalar_one_or_none()
        if dup is None:
            session.add(KnowledgeEdge(
                topic=doc.topic, from_node=name_to_id[src], to_node=name_to_id[dst], relation=relation,
            ))
            edge_count += 1
    await session.commit()
    return ok({"topic": doc.topic, "nodeCount": len(name_to_id), "edgeCount": edge_count})


@router.get("/{topic}")
async def get_graph(topic: str, session: AsyncSession = Depends(db.get_session)):
    nodes = (await session.execute(
        select(KnowledgeNode).where(KnowledgeNode.topic == topic)
    )).scalars().all()
    edges = (await session.execute(
        select(KnowledgeEdge).where(KnowledgeEdge.topic == topic)
    )).scalars().all()
    return ok({
        "topic": topic,
        "nodes": [
            {"id": n.id, "name": n.name, "description": n.description, "parentId": n.parent_id}
            for n in nodes
        ],
        "edges": [
            {"from": e.from_node, "to": e.to_node, "relation": e.relation} for e in edges
        ],
    })
