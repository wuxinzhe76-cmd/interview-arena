"""MySQL 异步访问层（SQLAlchemy 2.0 + aiomysql）。

启动时自动 CREATE DATABASE IF NOT EXISTS + create_all，
与各服务 sql/init.sql 中的显式 DDL 等价。
"""
from contextlib import asynccontextmanager
from urllib.parse import quote_plus

from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.orm import DeclarativeBase

from .config import CommonSettings


class Base(DeclarativeBase):
    pass


class Database:
    def __init__(self, settings: CommonSettings):
        self.settings = settings
        self._engine = None
        self._sessionmaker: async_sessionmaker[AsyncSession] | None = None

    def _url(self, with_db: bool) -> str:
        s = self.settings
        pwd = quote_plus(s.mysql_password)
        db = s.mysql_database if with_db else ""
        return f"mysql+aiomysql://{s.mysql_user}:{pwd}@{s.mysql_host}:{s.mysql_port}/{db}?charset=utf8mb4"

    async def init(self, base: type[DeclarativeBase]) -> None:
        # 先按服务逻辑分库建库
        server_engine = create_async_engine(self._url(False), isolation_level="AUTOCOMMIT")
        async with server_engine.connect() as conn:
            await conn.execute(text(
                f"CREATE DATABASE IF NOT EXISTS `{self.settings.mysql_database}` "
                "DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"
            ))
        await server_engine.dispose()

        self._engine = create_async_engine(
            self._url(True), pool_size=5, max_overflow=5, pool_recycle=3600, pool_pre_ping=True
        )
        self._sessionmaker = async_sessionmaker(self._engine, expire_on_commit=False)
        async with self._engine.begin() as conn:
            await conn.run_sync(base.metadata.create_all)

    @asynccontextmanager
    async def session(self):
        """脚本 / 事件消费 / worker 用的会话上下文（调用方自行 commit）。"""
        async with self._sessionmaker() as session:
            yield session

    async def get_session(self):
        """FastAPI 依赖注入用。"""
        async with self._sessionmaker() as session:
            yield session

    async def close(self) -> None:
        if self._engine is not None:
            await self._engine.dispose()
