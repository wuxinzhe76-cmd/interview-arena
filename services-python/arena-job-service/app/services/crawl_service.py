"""合规异步采集：优先公开 HTTP/API，robots.txt 校验 + SSRF 防护 + 限速。

并发 <= 1、请求间隔 >= 2s；不引入 Playwright（4C16G 内存约束）。
"""
import asyncio
import ipaddress
import re
import socket
import time
from urllib.parse import urlparse
from urllib.robotparser import RobotFileParser

import httpx
from loguru import logger

from common.db import Database
from common.errors import BusinessException
from common.es_client import EsClient
from common.llm_client import LlmClient
from common.response import ErrorCode

from ..models import CrawlTask, JobJd
from . import es_sync, jd_extract

USER_AGENT = "ArenaJobBot/1.0 (compliant job aggregator; contact: admin@interview-arena.local)"
_crawl_semaphore = asyncio.Semaphore(1)  # 单机并发 <= 1
_last_fetch_at = 0.0


def validate_public_url(url: str) -> None:
    """SSRF 防护：只允许 http(s) 公网地址，拒绝内网/回环/保留地址。"""
    parsed = urlparse(url)
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        raise BusinessException(ErrorCode.PARAMS_ERROR, "仅支持 http(s) 公网 URL")
    try:
        infos = socket.getaddrinfo(parsed.hostname, parsed.port or (443 if parsed.scheme == "https" else 80))
    except socket.gaierror as exc:
        raise BusinessException(ErrorCode.PARAMS_ERROR, f"域名无法解析: {parsed.hostname}") from exc
    for info in infos:
        ip = ipaddress.ip_address(info[4][0])
        if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved:
            raise BusinessException(ErrorCode.PARAMS_ERROR, "禁止采集内网/保留地址")


async def _robots_allowed(client: httpx.AsyncClient, url: str) -> bool:
    parsed = urlparse(url)
    robots_url = f"{parsed.scheme}://{parsed.netloc}/robots.txt"
    try:
        resp = await client.get(robots_url, timeout=10)
        if resp.status_code >= 400:
            return True  # 无 robots 视为允许
        parser = RobotFileParser()
        parser.parse(resp.text.splitlines())
        return parser.can_fetch(USER_AGENT, url)
    except httpx.HTTPError:
        return True


def _strip_html(html: str) -> str:
    text = re.sub(r"<script[\s\S]*?</script>|<style[\s\S]*?</style>", " ", html, flags=re.I)
    text = re.sub(r"<[^>]+>", " ", text)
    return re.sub(r"\s+", " ", text).strip()


async def fetch_and_extract(llm: LlmClient, url: str) -> dict:
    """抓取公开页面/API -> 结构化 JD 字段 + 技能树。"""
    global _last_fetch_at
    validate_public_url(url)
    async with _crawl_semaphore:
        wait = 2.0 - (time.monotonic() - _last_fetch_at)
        if wait > 0:
            await asyncio.sleep(wait)
        async with httpx.AsyncClient(
            headers={"User-Agent": USER_AGENT}, follow_redirects=True, timeout=30
        ) as client:
            if not await _robots_allowed(client, url):
                raise BusinessException(ErrorCode.FORBIDDEN_ERROR, "robots.txt 禁止抓取该 URL")
            resp = await client.get(url)
            _last_fetch_at = time.monotonic()
            resp.raise_for_status()
            content_type = resp.headers.get("content-type", "")

    if "json" in content_type:
        data = resp.json()
        if isinstance(data, list):
            data = data[0] if data else {}
        jd_text = str(data.get("description") or data.get("jdText") or data.get("content") or data)
        title = str(data.get("title") or data.get("jobTitle") or "未知岗位")
        company = str(data.get("company") or data.get("companyName") or "")
        city = str(data.get("city") or "")
    else:
        text = _strip_html(resp.text)
        title_match = re.search(r"<title>(.*?)</title>", resp.text, flags=re.I | re.S)
        title = title_match.group(1).strip() if title_match else "未知岗位"
        jd_text, company, city = text[:8000], "", ""
        if llm.available:
            try:
                meta = await llm.chat_json([
                    {"role": "system", "content": (
                        "从网页文本中抽取招聘信息，只输出 JSON："
                        '{"title":"岗位名","company":"公司","city":"城市"}。找不到的字段给空字符串。'
                    )},
                    {"role": "user", "content": text[:4000]},
                ])
                title = meta.get("title") or title
                company = meta.get("company", "")
                city = meta.get("city", "")
            except BusinessException:
                pass

    extracted = await jd_extract.extract_jd(llm, jd_text)
    return {
        "title": title[:128],
        "company": company[:128],
        "city": city[:64],
        "jd_text": jd_text,
        "skills": extracted["skills"],
        "experience": extracted["experience"],
        "education": extracted["education"],
    }


async def run_crawl_task(db: Database, es: EsClient, llm: LlmClient, task_id: int) -> None:
    """ARQ worker / 降级后台任务共用：执行采集并入库 + 同步 ES。"""
    async with db.session() as session:
        task = await session.get(CrawlTask, task_id)
        if task is None:
            logger.warning("采集任务不存在: {}", task_id)
            return
        task.status = "running"
        await session.commit()
        url, source, user_id = task.url, task.source, task.user_id

    try:
        fields = await fetch_and_extract(llm, url)
        async with db.session() as session:
            job = JobJd(
                source="crawl", source_url=url, title=fields["title"], company=fields["company"],
                city=fields["city"], jd_text=fields["jd_text"], skills_json=fields["skills"],
                experience=fields["experience"], education=fields["education"], status=1,
            )
            session.add(job)
            await session.commit()
            await session.refresh(job)
            await es_sync.sync_job(es, llm, job)
            task = await session.get(CrawlTask, task_id)
            task.status = "success"
            task.result_job_id = job.id
            await session.commit()
        logger.info("采集完成 task={} job={} source={} user={}", task_id, job.id, source, user_id)
    except Exception as exc:
        logger.warning("采集失败 task={}: {}", task_id, exc)
        async with db.session() as session:
            task = await session.get(CrawlTask, task_id)
            if task is not None:
                task.status = "failed"
                task.error = str(exc)[:512]
                await session.commit()
