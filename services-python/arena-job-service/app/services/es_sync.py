"""岗位 JD 同步 ES job_jd 索引（BM25 + 向量）。"""
from common.es_client import EsClient
from common.llm_client import LlmClient

from ..config import ES_INDEX

TEXT_FIELDS = ["title", "company", "jdText"]
EXTRA_MAPPINGS = {"city": {"type": "keyword"}, "jobId": {"type": "long"}}


async def ensure_job_index(es: EsClient) -> None:
    await es.ensure_index(ES_INDEX, TEXT_FIELDS, EXTRA_MAPPINGS)


async def sync_job(es: EsClient, llm: LlmClient, job) -> None:
    vector = await llm.embed_one_safe(f"{job.title} {job.company}\n{job.jd_text}"[:2000])
    doc = {
        "jobId": job.id,
        "title": job.title,
        "company": job.company,
        "city": job.city,
        "salaryMin": job.salary_min,
        "salaryMax": job.salary_max,
        "experience": job.experience,
        "education": job.education,
        "jdText": job.jd_text,
        "skills": [s.get("name") for s in (job.skills_json or [])],
    }
    if vector:
        doc["vector"] = vector
    await es.index_doc(ES_INDEX, str(job.id), doc)
