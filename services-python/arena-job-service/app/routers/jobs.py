"""岗位 JD：录入 / 分页 / 详情 / 混合检索 / 技能树重抽取。"""
from fastapi import APIRouter, Depends
from sqlalchemy import func, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from common.context import require_user
from common.errors import BusinessException
from common.response import ErrorCode, ok

from ..config import ES_INDEX
from ..models import JobJd
from ..runtime import db, es, llm
from ..schemas import JobAddRequest, JobQueryRequest, JobSearchRequest, job_to_vo
from ..services import es_sync, jd_extract

router = APIRouter(prefix="/api/job", tags=["job"])


@router.post("/add")
async def add_job(body: JobAddRequest, user_id: int = Depends(require_user),
                  session: AsyncSession = Depends(db.get_session)):
    job = JobJd(
        source="manual", source_url=body.sourceUrl, title=body.title, company=body.company,
        city=body.city, salary_min=body.salaryMin, salary_max=body.salaryMax,
        experience=body.experience, education=body.education, jd_text=body.jdText, status=0,
    )
    session.add(job)
    await session.commit()
    await session.refresh(job)
    extracted = await jd_extract.extract_jd(llm, job.jd_text)
    job.skills_json = extracted["skills"]
    job.experience = job.experience or extracted["experience"]
    job.education = job.education or extracted["education"]
    job.status = 1
    await session.commit()
    await es_sync.sync_job(es, llm, job)
    return ok(job_to_vo(job))


@router.post("/list/page")
async def list_jobs(body: JobQueryRequest, session: AsyncSession = Depends(db.get_session)):
    stmt = select(JobJd).where(JobJd.is_delete == 0)
    if body.keyword:
        like = f"%{body.keyword}%"
        stmt = stmt.where(or_(JobJd.title.like(like), JobJd.company.like(like)))
    if body.city:
        stmt = stmt.where(JobJd.city == body.city)
    if body.minSalary is not None:
        stmt = stmt.where(JobJd.salary_max >= body.minSalary)
    total = (await session.execute(
        select(func.count()).select_from(stmt.subquery())
    )).scalar_one()
    rows = (await session.execute(
        stmt.order_by(JobJd.id.desc())
        .offset((body.current - 1) * body.pageSize)
        .limit(body.pageSize)
    )).scalars().all()
    return ok({
        "records": [job_to_vo(j) for j in rows],
        "total": total, "current": body.current, "pageSize": body.pageSize,
    })


@router.post("/search")
async def search_jobs(body: JobSearchRequest):
    vector = await llm.embed_one_safe(body.keyword)
    filters = [{"term": {"city": body.city}}] if body.city else None
    hits = await es.hybrid_search(
        ES_INDEX, body.keyword, vector, es_sync.TEXT_FIELDS, size=body.size, filters=filters
    )
    return ok({"records": hits, "total": len(hits)})


@router.get("/{job_id}")
async def get_job(job_id: int, session: AsyncSession = Depends(db.get_session)):
    job = await session.get(JobJd, job_id)
    if job is None or job.is_delete:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "岗位不存在")
    return ok(job_to_vo(job))


@router.post("/{job_id}/extract")
async def re_extract(job_id: int, user_id: int = Depends(require_user),
                     session: AsyncSession = Depends(db.get_session)):
    job = await session.get(JobJd, job_id)
    if job is None or job.is_delete:
        raise BusinessException(ErrorCode.NOT_FOUND_ERROR, "岗位不存在")
    extracted = await jd_extract.extract_jd(llm, job.jd_text)
    job.skills_json = extracted["skills"]
    job.status = 1
    await session.commit()
    await es_sync.sync_job(es, llm, job)
    return ok(job_to_vo(job))
