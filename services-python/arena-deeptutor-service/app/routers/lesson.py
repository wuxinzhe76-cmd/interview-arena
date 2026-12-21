"""LangGraph 互动学习：开始精讲 / 提交测验答案（补弱循环）/ 会话详情。

结业时发 Kafka arena.tutor.knowledge.learned，题库服务据此生成 FSRS 复习项。
"""
import uuid
from datetime import datetime

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.kafka_bus import TOPIC_TUTOR_KNOWLEDGE_LEARNED, build_event
from common.response import ErrorCode, ok

from ..config import settings
from ..graph.flow import build_learning_graph
from ..models import LearningPath, LearningPathItem, TutorMessage, TutorSession
from ..runtime import bus, db, es, llm
from ..schemas import LessonAnswerRequest, LessonStartRequest

router = APIRouter(prefix="/api/tutor/lesson", tags=["lesson"])

# 图编译一次，全局复用（节点闭包持有 es/llm 单例）
learning_graph = build_learning_graph(es, llm)


def _quiz_vo(quiz: dict) -> dict:
    # 防答案泄露：只下发题目，参考答案与得分点留在服务端状态里
    return {"question": quiz.get("question", "")}


@router.post("/start")
async def start_lesson(body: LessonStartRequest, user_id: int = Depends(require_user),
                       session: AsyncSession = Depends(db.get_session)):
    item = None
    if body.pathItemId is not None:
        item = await session.get(LearningPathItem, body.pathItemId)
        if item is None:
            raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "学习条目不存在")
        path = await session.get(LearningPath, item.path_id)
        if path is None or path.user_id != user_id:
            raise BusinessException(ErrorCode.NO_AUTH_ERROR)
        knowledge_point, topic = item.knowledge_point, item.topic
        item.status = "learning"
    elif body.knowledgePoint:
        knowledge_point, topic = body.knowledgePoint, body.topic
    else:
        raise BusinessException(ErrorCode.PARAMS_ERROR, "pathItemId 与 knowledgePoint 至少传一个")

    tutor = TutorSession(
        id=uuid.uuid4().hex, user_id=user_id,
        path_item_id=item.id if item else None,
        knowledge_point=knowledge_point, topic=topic, status="active",
    )
    state = {
        "user_id": user_id, "session_id": tutor.id,
        "knowledge_point": knowledge_point, "topic": topic,
        "user_answer": None, "evaluation": None,
        "rounds": 0, "max_rounds": settings.lesson_max_rounds, "completed": False,
    }
    result = await learning_graph.ainvoke(state)
    tutor.state_json = result
    tutor.rounds = result.get("rounds", 0)
    session.add(tutor)
    session.add(TutorMessage(session_id=tutor.id, role="assistant", content=result.get("lesson", "")))
    session.add(TutorMessage(
        session_id=tutor.id, role="assistant",
        content=f"【测验】{result.get('quiz', {}).get('question', '')}",
    ))
    await session.commit()
    return ok({
        "sessionId": tutor.id, "knowledgePoint": knowledge_point, "topic": topic,
        "outline": result.get("outline", []), "lesson": result.get("lesson", ""),
        "quiz": _quiz_vo(result.get("quiz", {})), "rounds": tutor.rounds,
    })


@router.post("/answer")
async def answer_lesson(body: LessonAnswerRequest, user_id: int = Depends(require_user),
                        session: AsyncSession = Depends(db.get_session)):
    tutor = await session.get(TutorSession, body.sessionId)
    if tutor is None or tutor.user_id != user_id:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "学习会话不存在")
    if tutor.status == "completed":
        raise BusinessException(ErrorCode.OPERATION_ERROR, "会话已结业，请开始新的学习")

    state = dict(tutor.state_json or {})
    state["user_answer"] = body.answer
    result = await learning_graph.ainvoke(state)
    tutor.state_json = result
    tutor.rounds = result.get("rounds", 0)
    evaluation = result.get("evaluation") or {}
    completed = bool(result.get("completed"))

    session.add(TutorMessage(session_id=tutor.id, role="user", content=body.answer))
    session.add(TutorMessage(session_id=tutor.id, role="assistant", content=evaluation.get("feedback", "")))

    path_id = None
    if completed:
        tutor.status = "completed"
        if tutor.path_item_id:
            item = await session.get(LearningPathItem, tutor.path_item_id)
            if item is not None:
                item.status = "learned"
                item.score = evaluation.get("score")
                item.learned_at = datetime.now()
                path_id = item.path_id
                # 全部学完 -> 路径结业
                remaining = (await session.execute(
                    select(LearningPathItem).where(
                        LearningPathItem.path_id == item.path_id,
                        LearningPathItem.status != "learned",
                    )
                )).scalars().all()
                if not remaining:
                    path = await session.get(LearningPath, item.path_id)
                    if path is not None:
                        path.status = "completed"
        # 闭环信号：题库服务消费后关联八股/编码题并写入 FSRS 复习队列
        event = build_event(
            "tutor.knowledge.learned", user_id,
            knowledgePoint=tutor.knowledge_point, topic=tutor.topic,
            pathId=path_id, itemId=tutor.path_item_id, sessionId=tutor.id,
            score=evaluation.get("score"), relatedTags=[tutor.topic, tutor.knowledge_point],
        )
        await bus.send(TOPIC_TUTOR_KNOWLEDGE_LEARNED, event, key=str(user_id))
    else:
        session.add(TutorMessage(session_id=tutor.id, role="assistant", content=result.get("lesson", "")))
        session.add(TutorMessage(
            session_id=tutor.id, role="assistant",
            content=f"【测验】{result.get('quiz', {}).get('question', '')}",
        ))
    await session.commit()
    return ok({
        "sessionId": tutor.id, "completed": completed, "rounds": tutor.rounds,
        "evaluation": evaluation,
        "nextLesson": None if completed else result.get("lesson"),
        "nextQuiz": None if completed else _quiz_vo(result.get("quiz", {})),
    })


@router.get("/{session_id}")
async def get_lesson(session_id: str, user_id: int = Depends(require_user),
                     session: AsyncSession = Depends(db.get_session)):
    tutor = await session.get(TutorSession, session_id)
    if tutor is None or tutor.user_id != user_id:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "学习会话不存在")
    messages = (await session.execute(
        select(TutorMessage).where(TutorMessage.session_id == session_id).order_by(TutorMessage.id)
    )).scalars().all()
    state = tutor.state_json or {}
    return ok({
        "sessionId": tutor.id, "knowledgePoint": tutor.knowledge_point, "topic": tutor.topic,
        "status": tutor.status, "rounds": tutor.rounds,
        "lesson": state.get("lesson"), "quiz": _quiz_vo(state.get("quiz", {})),
        "evaluation": state.get("evaluation"),
        "messages": [
            {"role": m.role, "content": m.content,
             "createTime": m.create_time.isoformat() if m.create_time else None}
            for m in messages
        ],
    })
