"""请求 DTO（JSON 字段 camelCase，与 Java 侧 DTO 风格一致）。"""
from pydantic import BaseModel, Field


class JobAddRequest(BaseModel):
    title: str = Field(min_length=2, max_length=128)
    company: str = ""
    city: str = ""
    salaryMin: int | None = None
    salaryMax: int | None = None
    experience: str = ""
    education: str = ""
    jdText: str = Field(min_length=10)
    sourceUrl: str | None = None


class JobQueryRequest(BaseModel):
    current: int = Field(default=1, ge=1)
    pageSize: int = Field(default=10, ge=1, le=100)
    keyword: str | None = None
    city: str | None = None
    minSalary: int | None = None


class JobSearchRequest(BaseModel):
    keyword: str = Field(min_length=1)
    size: int = Field(default=10, ge=1, le=50)
    city: str | None = None


class ResumeAddRequest(BaseModel):
    name: str = ""
    rawText: str = Field(min_length=20)


class TargetSelectRequest(BaseModel):
    jobId: int


class MatchRequest(BaseModel):
    jobId: int
    resumeId: int | None = None


class RecommendRequest(BaseModel):
    resumeId: int | None = None
    topK: int = Field(default=10, ge=1, le=50)


class CrawlSubmitRequest(BaseModel):
    url: str = Field(min_length=10, max_length=512)
    source: str = "public_api"


def job_to_vo(job) -> dict:
    return {
        "id": job.id,
        "source": job.source,
        "sourceUrl": job.source_url,
        "title": job.title,
        "company": job.company,
        "city": job.city,
        "salaryMin": job.salary_min,
        "salaryMax": job.salary_max,
        "experience": job.experience,
        "education": job.education,
        "jdText": job.jd_text,
        "skills": job.skills_json or [],
        "status": job.status,
        "createTime": job.create_time.isoformat() if job.create_time else None,
    }


def resume_to_vo(resume) -> dict:
    return {
        "id": resume.id,
        "userId": resume.user_id,
        "name": resume.name,
        "rawText": resume.raw_text,
        "skills": resume.skills_json or [],
        "projects": resume.projects_json or [],
        "education": resume.education,
        "yearsExp": resume.years_exp,
        "createTime": resume.create_time.isoformat() if resume.create_time else None,
    }
