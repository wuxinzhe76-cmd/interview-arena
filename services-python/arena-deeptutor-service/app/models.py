"""db_tutor ORM 模型（与 sql/init.sql 等价）。"""
from datetime import datetime

from sqlalchemy import BigInteger, DateTime, Float, Integer, JSON, SmallInteger, String, Text
from sqlalchemy.orm import Mapped, mapped_column

from common.db import Base


class LearningDoc(Base):
    __tablename__ = "learning_doc"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    topic: Mapped[str] = mapped_column(String(64), default="通用", index=True)
    title: Mapped[str] = mapped_column(String(256))
    source_url: Mapped[str | None] = mapped_column(String(512))
    content: Mapped[str] = mapped_column(Text)
    tags_json: Mapped[list | None] = mapped_column(JSON)
    chunk_count: Mapped[int] = mapped_column(Integer, default=0)
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)
    update_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now, onupdate=datetime.now)
    is_delete: Mapped[int] = mapped_column(SmallInteger, default=0)


class KnowledgeNode(Base):
    __tablename__ = "knowledge_node"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    topic: Mapped[str] = mapped_column(String(64))
    name: Mapped[str] = mapped_column(String(128))
    description: Mapped[str | None] = mapped_column(Text)
    parent_id: Mapped[int | None] = mapped_column(BigInteger)
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)


class KnowledgeEdge(Base):
    __tablename__ = "knowledge_edge"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    topic: Mapped[str] = mapped_column(String(64), index=True)
    from_node: Mapped[int] = mapped_column(BigInteger)
    to_node: Mapped[int] = mapped_column(BigInteger)
    relation: Mapped[str] = mapped_column(String(32), default="related")


class GapReport(Base):
    __tablename__ = "gap_report"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, index=True)
    job_id: Mapped[int] = mapped_column(BigInteger, default=0)
    gap_json: Mapped[list | None] = mapped_column(JSON)
    covered_json: Mapped[list | None] = mapped_column(JSON)
    score: Mapped[float] = mapped_column(Float, default=0.0)
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)


class LearningPath(Base):
    __tablename__ = "learning_path"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, index=True)
    job_id: Mapped[int] = mapped_column(BigInteger, default=0)
    gap_report_id: Mapped[int | None] = mapped_column(BigInteger)
    title: Mapped[str] = mapped_column(String(256), default="")
    status: Mapped[str] = mapped_column(String(16), default="active")
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)
    update_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now, onupdate=datetime.now)


class LearningPathItem(Base):
    __tablename__ = "learning_path_item"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    path_id: Mapped[int] = mapped_column(BigInteger, index=True)
    seq: Mapped[int] = mapped_column(Integer, default=0)
    knowledge_point: Mapped[str] = mapped_column(String(128))
    topic: Mapped[str] = mapped_column(String(64), default="通用")
    reason: Mapped[str] = mapped_column(String(256), default="")
    status: Mapped[str] = mapped_column(String(16), default="pending")
    score: Mapped[float | None] = mapped_column(Float)
    learned_at: Mapped[datetime | None] = mapped_column(DateTime)


class TutorSession(Base):
    __tablename__ = "tutor_session"

    id: Mapped[str] = mapped_column(String(32), primary_key=True)
    user_id: Mapped[int] = mapped_column(BigInteger, index=True)
    path_item_id: Mapped[int | None] = mapped_column(BigInteger)
    knowledge_point: Mapped[str] = mapped_column(String(128))
    topic: Mapped[str] = mapped_column(String(64), default="通用")
    status: Mapped[str] = mapped_column(String(16), default="active")
    rounds: Mapped[int] = mapped_column(Integer, default=0)
    state_json: Mapped[dict | None] = mapped_column(JSON)
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)
    update_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now, onupdate=datetime.now)


class TutorMessage(Base):
    __tablename__ = "tutor_message"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    session_id: Mapped[str] = mapped_column(String(32), index=True)
    role: Mapped[str] = mapped_column(String(16))
    content: Mapped[str] = mapped_column(Text)
    create_time: Mapped[datetime] = mapped_column(DateTime, default=datetime.now)
