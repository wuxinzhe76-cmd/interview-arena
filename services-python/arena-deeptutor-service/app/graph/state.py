"""LangGraph 学习流状态定义（持久化到 tutor_session.state_json）。"""
from typing import TypedDict


class LessonState(TypedDict, total=False):
    user_id: int
    session_id: str
    knowledge_point: str
    topic: str
    docs: list[str]            # ES 检索到的开源资料上下文
    outline: list[str]         # 精讲大纲
    lesson: str                # 精讲正文（Markdown）
    quiz: dict                 # {question, referenceAnswer, keyPoints}
    user_answer: str | None    # 为空 -> 生成精讲；非空 -> 评估答案
    evaluation: dict | None    # {score, passed, feedback, weakPoints}
    rounds: int                # 已评估轮数
    max_rounds: int            # 补弱循环上限（防死循环）
    completed: bool
