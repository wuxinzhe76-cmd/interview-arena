"""db_job ORM 模型（与 sql/init.sql 等价）。"""
from datetime import datetime

from sqlalchemy import BigInteger, DateTime, Float, Integer, JSON, SmallInteger, String, Text
from sqlalchemy.orm import Mapped, mapped_column

from common.db import Base


class JobJd(Base):
    __tablename__ = "job_jd"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    source: Mapped[str] = mapped_column(String(32), default="manual")
    source_url: Mapped[str | None] = mapped_column(String(512))
    title: Mapped[str] = mapped_column(String(128))
    company: Mapped[str] = mapped_column(String(128), default="")
    city: Mapped[str] = mapped_column(String(64), default="", index=True)
    salary_min: Mapped[int | None] = mapped_column(Integer)
    salary_max: Mapped[int | None] = mapped_column(Integer)
    experience: Mapped[str] = mapped_column(String(64), default="")
    education: Mapped[str] = mapped_column(String(64), default="")
    jd_text: Mapped[str] = mapped_column(Text)
    skills_json: Mapped[list | None] = mapped_column(JSON)
    status: Mapped[int] = mapped_column(SmallInteger, default=0, index=True)  # 0待抽取 1就绪
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)
    update_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now, onupdate=datetime.now)
    is_delete: Mapped[int] = mapped_column(SmallInteger, default=0)


class UserResume(Base):
    __tablename__ = "user_resume"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, index=True)
    name: Mapped[str] = mapped_column(String(64), default="")
    raw_text: Mapped[str] = mapped_column(Text)
    skills_json: Mapped[list | None] = mapped_column(JSON)
    projects_json: Mapped[list | None] = mapped_column(JSON)
    education: Mapped[str] = mapped_column(String(64), default="")
    years_exp: Mapped[int] = mapped_column(Integer, default=0)
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)
    update_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now, onupdate=datetime.now)
    is_delete: Mapped[int] = mapped_column(SmallInteger, default=0)


class UserTargetJob(Base):
    __tablename__ = "user_target_job"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, unique=True)
    job_id: Mapped[int] = mapped_column(BigInteger)
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)
    update_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now, onupdate=datetime.now)


class JobMatchResult(Base):
    __tablename__ = "job_match_result"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, index=True)
    resume_id: Mapped[int] = mapped_column(BigInteger)
    job_id: Mapped[int] = mapped_column(BigInteger)
    match_score: Mapped[float] = mapped_column(Float, default=0.0)
    gap_json: Mapped[list | None] = mapped_column(JSON)
    detail_json: Mapped[dict | None] = mapped_column(JSON)
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)


class CrawlTask(Base):
    __tablename__ = "crawl_task"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, index=True)
    source: Mapped[str] = mapped_column(String(64), default="public_api")
    url: Mapped[str] = mapped_column(String(512))
    status: Mapped[str] = mapped_column(String(16), default="queued", index=True)
    result_job_id: Mapped[int | None] = mapped_column(BigInteger)
    error: Mapped[str | None] = mapped_column(String(512))
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)
    update_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now, onupdate=datetime.now)
