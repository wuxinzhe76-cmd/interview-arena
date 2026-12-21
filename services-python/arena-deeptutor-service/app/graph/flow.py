"""LangGraph 学习流编排。

首轮（user_answer 为空）：
    START -> retrieve_context -> plan_outline -> teach -> quiz -> END
答题轮（user_answer 非空）：
    START -> evaluate -> (通过或达最大轮数 ? finish : teach -> quiz 补弱循环) -> END
"""
from langgraph.graph import END, START, StateGraph

from common.es_client import EsClient
from common.llm_client import LlmClient

from .nodes import build_nodes
from .state import LessonState


def build_learning_graph(es: EsClient, llm: LlmClient):
    nodes = build_nodes(es, llm)
    builder = StateGraph(LessonState)
    for name, fn in nodes.items():
        builder.add_node(name, fn)

    def route_start(state: LessonState) -> str:
        return "evaluate" if state.get("user_answer") else "retrieve_context"

    builder.add_conditional_edges(
        START, route_start, {"retrieve_context": "retrieve_context", "evaluate": "evaluate"}
    )
    builder.add_edge("retrieve_context", "plan_outline")
    builder.add_edge("plan_outline", "teach")
    builder.add_edge("teach", "quiz")
    builder.add_edge("quiz", END)

    def route_evaluation(state: LessonState) -> str:
        evaluation = state.get("evaluation") or {}
        if evaluation.get("passed") or state.get("rounds", 0) >= state.get("max_rounds", 3):
            return "finish"
        return "teach"  # 补弱循环：重讲薄弱点 + 换新题

    builder.add_conditional_edges("evaluate", route_evaluation, {"finish": "finish", "teach": "teach"})
    builder.add_edge("finish", END)
    return builder.compile()
