"""请求 DTO 与 VO 转换（JSON 字段 camelCase）。"""
from pydantic import BaseModel, Field


class DocAddRequest(BaseModel):
    topic: str = "通用"
    title: str = Field(min_length=2, max_length=256)
    sourceUrl: str | None = None
    content: str = Field(min_length=50)
    tags: list[str] = []


class DocSearchRequest(BaseModel):
    keyword: str = Field(min_length=1)
    topic: str | None = None
    size: int = Field(default=10, ge=1, le=50)


class GraphBuildRequest(BaseModel):
    docId: int


class GapAnalyzeRequest(BaseModel):
    # 可选：题库 FSRS 掌握度画像 {知识点: 分数0-100}，>=60 视为已掌握
    mastery: dict[str, float] | None = None


class PathGenerateRequest(BaseModel):
    gapReportId: int | None = None


class LessonStartRequest(BaseModel):
    pathItemId: int | None = None
    knowledgePoint: str | None = None
    topic: str = "通用"


class LessonAnswerRequest(BaseModel):
    sessionId: str
    answer: str = Field(min_length=1)


class ChatRequest(BaseModel):
    question: str = Field(min_length=1)
    topic: str | None = None


def doc_to_vo(doc) -> dict:
    return {
        "id": doc.id,
        "topic": doc.topic,
        "title": doc.title,
        "sourceUrl": doc.source_url,
        "content": doc.content,
        "tags": doc.tags_json or [],
        "chunkCount": doc.chunk_count,
        "createTime": doc.create_time.isoformat() if doc.create_time else None,
    }


def gap_to_vo(report) -> dict:
    return {
        "id": report.id,
        "userId": report.user_id,
        "jobId": report.job_id,
        "gapSkills": report.gap_json or [],
        "coveredSkills": report.covered_json or [],
        "score": report.score,
        "createTime": report.create_time.isoformat() if report.create_time else None,
    }


def item_to_vo(item) -> dict:
    return {
        "id": item.id,
        "seq": item.seq,
        "knowledgePoint": item.knowledge_point,
        "topic": item.topic,
        "reason": item.reason,
        "status": item.status,
        "score": item.score,
        "learnedAt": item.learned_at.isoformat() if item.learned_at else None,
    }


def path_to_vo(path, items: list) -> dict:
    learned = sum(1 for i in items if i.status == "learned")
    return {
        "id": path.id,
        "userId": path.user_id,
        "jobId": path.job_id,
        "gapReportId": path.gap_report_id,
        "title": path.title,
        "status": path.status,
        "progress": {"learned": learned, "total": len(items)},
        "items": [item_to_vo(i) for i in items],
        "createTime": path.create_time.isoformat() if path.create_time else None,
    }
