"""学习流节点实现：全部异步，LLM 不可用时规则降级，保证流程可跑通。"""
from loguru import logger

from common.errors import BusinessException
from common.es_client import EsClient
from common.llm_client import LlmClient

from ..config import ES_INDEX, settings
from ..services.es_sync import TEXT_FIELDS
from .state import LessonState

DEFAULT_OUTLINE = ["概念与定位", "核心原理", "实际开发中的应用", "常见误区与面试考点"]


def build_nodes(es: EsClient, llm: LlmClient) -> dict:
    async def retrieve_context(state: LessonState) -> dict:
        query = f"{state['knowledge_point']} {state.get('topic', '')}".strip()
        vector = await llm.embed_one_safe(query)
        filters = [{"term": {"topic": state["topic"]}}] if state.get("topic") and state["topic"] != "通用" else None
        hits = await es.hybrid_search(ES_INDEX, query, vector, TEXT_FIELDS, size=3, filters=filters)
        docs = [str(h.get("content", ""))[:1500] for h in hits]
        return {"docs": docs}

    async def plan_outline(state: LessonState) -> dict:
        if llm.available:
            try:
                data = await llm.chat_json([
                    {"role": "system", "content": (
                        "你是技术课程设计师。为指定知识点设计 4-6 节精讲大纲，只输出 JSON："
                        '{"outline":["小节标题"]}。面向求职面试，突出原理 + 实战。'
                    )},
                    {"role": "user", "content": f"知识点：{state['knowledge_point']}（主题：{state.get('topic', '')}）"},
                ])
                outline = [str(x) for x in data.get("outline", []) if x]
                if outline:
                    return {"outline": outline[:6]}
            except (BusinessException, ValueError, TypeError) as exc:
                logger.warning("大纲 LLM 生成失败，用默认大纲: {}", exc)
        return {"outline": DEFAULT_OUTLINE}

    async def teach(state: LessonState) -> dict:
        context = "\n\n".join(state.get("docs", []))[:4000] or "（无检索资料，凭通用知识讲解）"
        focus = ""
        evaluation = state.get("evaluation")
        if evaluation and not evaluation.get("passed"):
            # 补弱循环：针对上一轮薄弱点重讲
            focus = (
                f"\n上一轮测验未通过（{evaluation.get('score')} 分），"
                f"薄弱点：{evaluation.get('weakPoints')}。本轮精讲必须重点讲透这些薄弱点。"
            )
        if llm.available:
            try:
                lesson = await llm.chat([
                    {"role": "system", "content": (
                        "你是 DeepTutor 技术精讲教练。基于开源资料上下文，按大纲输出 Markdown 精讲："
                        "每个小节讲原理 + 实际开发用途 + 面试考点，代码示例用代码块。"
                        "总长 800-1500 字，不要出测验题。" + focus
                    )},
                    {"role": "user", "content": (
                        f"知识点：{state['knowledge_point']}\n大纲：{state.get('outline')}\n\n资料上下文：\n{context}"
                    )},
                ], temperature=0.4, max_tokens=2500)
                return {"lesson": lesson}
            except BusinessException as exc:
                logger.warning("精讲 LLM 生成失败，降级资料拼接: {}", exc)
        fallback = f"## {state['knowledge_point']} 精讲（资料模式）\n\n"
        fallback += "\n\n".join(state.get("docs", [])) or (
            f"暂无 {state['knowledge_point']} 的开源资料，请先通过 /api/tutor/doc/add 导入学习文档。"
        )
        return {"lesson": fallback}

    async def quiz(state: LessonState) -> dict:
        if llm.available:
            try:
                data = await llm.chat_json([
                    {"role": "system", "content": (
                        "你是面试考官。基于精讲内容出 1 道简答测验题，只输出 JSON："
                        '{"question":"题目","referenceAnswer":"参考答案要点","keyPoints":["得分关键词"]}。'
                        "题目要考察原理理解和实战应用，不要选择题。"
                    )},
                    {"role": "user", "content": f"知识点：{state['knowledge_point']}\n精讲：{state.get('lesson', '')[:3000]}"},
                ])
                if data.get("question"):
                    return {"quiz": {
                        "question": str(data["question"]),
                        "referenceAnswer": str(data.get("referenceAnswer", "")),
                        "keyPoints": [str(k) for k in data.get("keyPoints", [])],
                    }}
            except (BusinessException, ValueError, TypeError) as exc:
                logger.warning("测验 LLM 生成失败，用默认题: {}", exc)
        return {"quiz": {
            "question": f"请讲解 {state['knowledge_point']} 的核心原理，并结合实际开发说明它解决什么问题、有哪些常见坑。",
            "referenceAnswer": "；".join(state.get("outline", DEFAULT_OUTLINE)),
            "keyPoints": state.get("outline", DEFAULT_OUTLINE),
        }}

    async def evaluate(state: LessonState) -> dict:
        answer = state.get("user_answer") or ""
        quiz_data = state.get("quiz") or {}
        evaluation = None
        if llm.available:
            try:
                data = await llm.chat_json([
                    {"role": "system", "content": (
                        "你是阅卷教练。对照参考答案评估学员回答，只输出 JSON："
                        '{"score":0到100整数,"feedback":"三句话点评（对错/遗漏/改进）",'
                        '"weakPoints":["未掌握的子知识点"]}。评分客观，要点覆盖给分。'
                    )},
                    {"role": "user", "content": (
                        f"题目：{quiz_data.get('question')}\n参考答案：{quiz_data.get('referenceAnswer')}\n"
                        f"得分关键词：{quiz_data.get('keyPoints')}\n学员回答：{answer[:3000]}"
                    )},
                ])
                score = max(0, min(100, int(data.get("score", 0))))
                evaluation = {
                    "score": score,
                    "passed": score >= settings.lesson_pass_score,
                    "feedback": str(data.get("feedback", "")),
                    "weakPoints": [str(w) for w in data.get("weakPoints", [])],
                }
            except (BusinessException, ValueError, TypeError) as exc:
                logger.warning("评估 LLM 失败，走关键词降级: {}", exc)
        if evaluation is None:
            # 规则降级：按得分关键词命中率给分
            key_points = quiz_data.get("keyPoints") or []
            hit = sum(1 for k in key_points if k and k.lower() in answer.lower())
            score = int(hit / len(key_points) * 100) if key_points else (60 if len(answer) >= 50 else 30)
            evaluation = {
                "score": score,
                "passed": score >= settings.lesson_pass_score,
                "feedback": f"关键词命中 {hit}/{len(key_points)}，建议覆盖更多核心要点。",
                "weakPoints": [k for k in key_points if k.lower() not in answer.lower()],
            }
        return {"evaluation": evaluation, "rounds": state.get("rounds", 0) + 1}

    async def finish(state: LessonState) -> dict:
        return {"completed": True}

    return {
        "retrieve_context": retrieve_context,
        "plan_outline": plan_outline,
        "teach": teach,
        "quiz": quiz,
        "evaluate": evaluate,
        "finish": finish,
    }
