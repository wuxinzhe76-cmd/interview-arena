"""Elasticsearch 8.11 异步客户端：BM25 + 1024 维向量统一索引，RRF 融合。

索引 analyzer 优先 ik_max_word（服务器已装 IK 8.11），失败自动回退 standard。
"""
from elasticsearch import AsyncElasticsearch
from loguru import logger

from .config import CommonSettings

VECTOR_FIELD = "vector"


class EsClient:
    def __init__(self, settings: CommonSettings):
        self.settings = settings
        self.client = AsyncElasticsearch(hosts=[settings.es_url], request_timeout=15)

    async def close(self) -> None:
        await self.client.close()

    async def ensure_index(self, index: str, text_fields: list[str], extra_mappings: dict | None = None) -> None:
        """建索引（幂等）：文本字段 + dense_vector(1024, cosine)。"""
        try:
            if await self.client.indices.exists(index=index):
                return
        except Exception as exc:
            logger.warning("ES 不可用，跳过建索引 {}: {}", index, exc)
            return

        for analyzer in ("ik_max_word", "standard"):
            properties = {
                field: {"type": "text", "analyzer": analyzer} for field in text_fields
            }
            properties[VECTOR_FIELD] = {
                "type": "dense_vector",
                "dims": self.settings.embedding_dims,
                "index": True,
                "similarity": "cosine",
            }
            if extra_mappings:
                properties.update(extra_mappings)
            try:
                await self.client.indices.create(index=index, mappings={"properties": properties})
                logger.info("ES 索引已创建: {} (analyzer={})", index, analyzer)
                return
            except Exception as exc:
                if analyzer == "standard":
                    logger.warning("ES 建索引失败 {}: {}", index, exc)
                # ik 不可用时回退 standard 再试一次

    async def index_doc(self, index: str, doc_id: str, doc: dict) -> bool:
        try:
            await self.client.index(index=index, id=doc_id, document=doc)
            return True
        except Exception as exc:
            logger.warning("ES 写入失败 index={} id={}: {}", index, doc_id, exc)
            return False

    async def delete_doc(self, index: str, doc_id: str) -> None:
        try:
            await self.client.delete(index=index, id=doc_id)
        except Exception:
            pass

    async def hybrid_search(
        self,
        index: str,
        query_text: str,
        query_vector: list[float] | None,
        text_fields: list[str],
        size: int = 10,
        filters: list[dict] | None = None,
    ) -> list[dict]:
        """BM25 + kNN 双路召回，RRF（k=60）融合排序。向量为空时退化为纯 BM25。"""
        bm25_hits: list[dict] = []
        knn_hits: list[dict] = []
        bool_query: dict = {
            "must": [{"multi_match": {"query": query_text, "fields": text_fields}}]
        }
        if filters:
            bool_query["filter"] = filters
        try:
            resp = await self.client.search(
                index=index, query={"bool": bool_query}, size=size, source_excludes=[VECTOR_FIELD]
            )
            bm25_hits = [dict(hit["_source"], _id=hit["_id"]) for hit in resp["hits"]["hits"]]
        except Exception as exc:
            logger.warning("ES BM25 检索失败 index={}: {}", index, exc)

        if query_vector:
            knn: dict = {
                "field": VECTOR_FIELD,
                "query_vector": query_vector,
                "k": size,
                "num_candidates": max(50, size * 5),
            }
            if filters:
                knn["filter"] = filters
            try:
                resp = await self.client.search(
                    index=index, knn=knn, size=size, source_excludes=[VECTOR_FIELD]
                )
                knn_hits = [dict(hit["_source"], _id=hit["_id"]) for hit in resp["hits"]["hits"]]
            except Exception as exc:
                logger.warning("ES kNN 检索失败 index={}: {}", index, exc)

        # RRF 融合：score = Σ 1 / (60 + rank)
        scores: dict[str, float] = {}
        docs: dict[str, dict] = {}
        for hits in (bm25_hits, knn_hits):
            for rank, hit in enumerate(hits):
                doc_id = str(hit.get("_id"))
                scores[doc_id] = scores.get(doc_id, 0.0) + 1.0 / (60 + rank + 1)
                docs[doc_id] = hit
        ranked = sorted(scores.items(), key=lambda kv: kv[1], reverse=True)[:size]
        return [dict(docs[doc_id], _rrf_score=round(score, 6)) for doc_id, score in ranked]
