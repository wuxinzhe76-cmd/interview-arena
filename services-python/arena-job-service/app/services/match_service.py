"""简历-JD 语义匹配与推荐排序。

匹配分 = 0.7 * 技能加权覆盖率 + 0.3 * 简历/JD 向量语义相似度（LLM 可用时）。
"""
import math

from common.llm_client import LlmClient


def _norm(name: str) -> str:
    return name.strip().lower().replace(" ", "")


def skill_coverage(jd_skills: list[dict], resume_skills: list[str]) -> dict:
    """技能加权覆盖率 + 覆盖/Gap 明细。"""
    resume_set = {_norm(s) for s in resume_skills}
    covered, gap = [], []
    total_weight, covered_weight = 0, 0
    for skill in jd_skills:
        weight = int(skill.get("weight", 3))
        total_weight += weight
        if _norm(skill.get("name", "")) in resume_set:
            covered.append(skill)
            covered_weight += weight
        else:
            gap.append(skill)
    gap.sort(key=lambda s: int(s.get("weight", 3)), reverse=True)
    coverage = covered_weight / total_weight * 100 if total_weight else 0.0
    return {"coverage": coverage, "covered": covered, "gap": gap}


def _cosine(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b))
    na = math.sqrt(sum(x * x for x in a))
    nb = math.sqrt(sum(y * y for y in b))
    return dot / (na * nb) if na and nb else 0.0


async def compute_match(llm: LlmClient, jd_skills: list[dict], resume_skills: list[str],
                        jd_text: str, resume_text: str) -> dict:
    result = skill_coverage(jd_skills, resume_skills)
    semantic = None
    if llm.available and jd_text and resume_text:
        try:
            vectors = await llm.embed([jd_text[:2000], resume_text[:2000]])
            semantic = max(0.0, _cosine(vectors[0], vectors[1])) * 100
        except Exception:
            semantic = None
    score = result["coverage"] if semantic is None else 0.7 * result["coverage"] + 0.3 * semantic
    gap_names = [s["name"] for s in result["gap"][:5]]
    suggestion = (
        "优先补齐高权重 Gap 技能：" + "、".join(gap_names)
        if gap_names else "技能覆盖良好，可进入模拟面试实战压测"
    )
    return {
        "matchScore": round(score, 2),
        "coverageScore": round(result["coverage"], 2),
        "semanticScore": round(semantic, 2) if semantic is not None else None,
        "coveredSkills": result["covered"],
        "gapSkills": result["gap"],
        "suggestion": suggestion,
    }
