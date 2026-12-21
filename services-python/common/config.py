"""公共配置基类：全部通过环境变量注入（与 docker-compose / .env 对齐）。"""
from pydantic_settings import BaseSettings, SettingsConfigDict


class CommonSettings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    # 服务身份（各服务子类覆盖）
    service_name: str = "arena-service"
    service_port: int = 8000

    # MySQL（按服务逻辑分库：db_job / db_tutor）
    mysql_host: str = "localhost"
    mysql_port: int = 3306
    mysql_user: str = "root"
    mysql_password: str = "Arena@2026SecurePwd"
    mysql_database: str = "interview_arena"

    # Redis（会话 / 爬虫轻量队列）
    redis_host: str = "localhost"
    redis_port: int = 6379
    redis_password: str = "Redis@2026Secure"
    redis_db: int = 0

    # Elasticsearch 8.11（BM25 + 1024 维向量统一索引）
    es_host: str = "localhost"
    es_port: int = 9200
    es_scheme: str = "http"

    # Kafka（全栈唯一消息总线）
    kafka_bootstrap_servers: str = "localhost:9092"

    # Nacos 注册中心
    nacos_enabled: bool = True
    nacos_server: str = "http://localhost:8848"
    nacos_namespace: str = ""
    nacos_group: str = "DEFAULT_GROUP"
    # 注册 IP：容器内默认自动探测本机 IP，可用 SERVICE_IP 显式覆盖
    service_ip: str = ""

    # DashScope（OpenAI 兼容模式）
    ai_dashscope_api_key: str = ""
    llm_base_url: str = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    llm_model: str = "qwen-plus"
    embedding_model: str = "text-embedding-v3"
    embedding_dims: int = 1024

    # 可观测（Span -> Kafka -> ClickHouse）
    observability_enabled: bool = True

    # 日志（仅本地滚动文件，不进 ES）
    log_dir: str = "logs"
    log_level: str = "INFO"

    @property
    def es_url(self) -> str:
        return f"{self.es_scheme}://{self.es_host}:{self.es_port}"

    @property
    def redis_url(self) -> str:
        pwd = f":{self.redis_password}@" if self.redis_password else ""
        return f"redis://{pwd}{self.redis_host}:{self.redis_port}/{self.redis_db}"
