"""LLM 结构化抽取：JD 技能树 / 简历解析。LLM 不可用时走关键词规则降级。"""
import re

from loguru import logger

from common.errors import BusinessException
from common.llm_client import LlmClient

# 常见技能关键词（canonical -> 别名），用于无 LLM 时的规则降级
SKILL_KEYWORDS: dict[str, list[str]] = {
    "Java": ["java"], "Python": ["python"], "Go": ["golang", " go "], "C++": ["c++"],
    "Spring Boot": ["spring boot", "springboot"], "Spring Cloud": ["spring cloud"],
    "Spring": ["spring"], "MyBatis": ["mybatis"], "Netty": ["netty"],
    "JVM": ["jvm"], "多线程": ["多线程", "并发编程", "juc"],
    "MySQL": ["mysql"], "Redis": ["redis"], "PostgreSQL": ["postgresql", "postgres"],
    "MongoDB": ["mongodb"], "Elasticsearch": ["elasticsearch", " es "],
    "Kafka": ["kafka"], "RabbitMQ": ["rabbitmq"], "RocketMQ": ["rocketmq"],
    "微服务": ["微服务"], "分布式": ["分布式"], "Nacos": ["nacos"], "Sentinel": ["sentinel"],
    "Docker": ["docker"], "Kubernetes": ["kubernetes", "k8s"], "Linux": ["linux"],
    "CI/CD": ["ci/cd", "jenkins", "gitlab ci"], "Git": ["git"],
    "数据结构与算法": ["数据结构", "算法"], "设计模式": ["设计模式"],
    "React": ["react"], "Vue": ["vue"], "Next.js": ["next.js", "nextjs"],
    "TypeScript": ["typescript"], "Node.js": ["node.js", "nodejs"],
    "大模型": ["大模型", "llm", "大语言模型"], "RAG": ["rag", "检索增强"],
    "Agent": ["agent", "智能体"], "LangChain": ["langchain"], "LangGraph": ["langgraph"],
    "Prompt工程": ["prompt"], "MCP": ["mcp"], "微调": ["微调", "fine-tune", "sft"],
    "LoRA": ["lora"], "PyTorch": ["pytorch"], "Transformer": ["transformer"],
    "机器学习": ["机器学习"], "深度学习": ["深度学习"], "向量数据库": ["向量数据库", "milvus"],
    "Flink": ["flink"], "Spark": ["spark"], "Hadoop": ["hadoop"], "gRPC": ["grpc"],
    "FastAPI": ["fastapi"], "Django": ["django"], "ClickHouse": ["clickhouse"],
}


def keyword_skills(text: str) -> list[dict]:
    """规则降级：按关键词命中次数估权重（1-5），默认 level=熟悉。"""
    lowered = f" {text.lower()} "
    skills = []
    for canonical, aliases in SKILL_KEYWORDS.items():
        count = sum(lowered.count(alias) for alias in aliases)
        if count > 0:
            skills.append({"name": canonical, "level": "熟悉", "weight": min(5, count)})
    skills.sort(key=lambda s: s["weight"], reverse=True)
    return skills


def keyword_skill_names(text: str) -> list[str]:
    return [s["name"] for s in keyword_skills(text)]


async def extract_jd(llm: LlmClient, jd_text: str) -> dict:
    """返回 {"skills": [{name,level,weight}], "experience": str, "education": str}。"""
    if llm.available:
        try:
            data = await llm.chat_json([
                {"role": "system", "content": (
                    "你是招聘 JD 结构化抽取引擎。从 JD 中抽取技能树，只输出 JSON，格式："
                    '{"skills":[{"name":"技能名","level":"了解|熟悉|精通","weight":1到5的整数}],'
                    '"experience":"经验要求","education":"学历要求"}。'
                    "weight 表示该技能在岗位中的重要度，技能名用业界通用写法（如 Spring Boot、Kafka）。"
                )},
                {"role": "user", "content": jd_text[:6000]},
            ])
            skills = [
                {
                    "name": str(s.get("name", "")).strip(),
                    "level": s.get("level", "熟悉"),
                    "weight": max(1, min(5, int(s.get("weight", 3)))),
                }
                for s in data.get("skills", []) if s.get("name")
            ]
            if skills:
                return {
                    "skills": skills,
                    "experience": str(data.get("experience", "")),
                    "education": str(data.get("education", "")),
                }
        except (BusinessException, ValueError, TypeError) as exc:
            logger.warning("JD LLM 抽取失败，走关键词降级: {}", exc)
    return {"skills": keyword_skills(jd_text), "experience": "", "education": ""}


async def parse_resume(llm: LlmClient, raw_text: str) -> dict:
    """返回 {"skills": [name], "projects": [...], "education": str, "yearsExp": int}。"""
    if llm.available:
        try:
            data = await llm.chat_json([
                {"role": "system", "content": (
                    "你是简历解析引擎。只输出 JSON，格式："
                    '{"skills":["技能名"],"projects":[{"name":"项目名","description":"一句话描述",'
                    '"techStack":["技术栈"]}],"education":"学历","yearsExp":整数工作年限}。'
                    "技能名用业界通用写法，无法确定的字段给空值。"
                )},
                {"role": "user", "content": raw_text[:8000]},
            ])
            return {
                "skills": [str(s).strip() for s in data.get("skills", []) if s],
                "projects": data.get("projects", []) or [],
                "education": str(data.get("education", "")),
                "yearsExp": max(0, int(data.get("yearsExp", 0) or 0)),
            }
        except (BusinessException, ValueError, TypeError) as exc:
            logger.warning("简历 LLM 解析失败，走关键词降级: {}", exc)
    years = 0
    match = re.search(r"(\d+)\s*年", raw_text)
    if match:
        years = int(match.group(1))
    return {"skills": keyword_skill_names(raw_text), "projects": [], "education": "", "yearsExp": years}
