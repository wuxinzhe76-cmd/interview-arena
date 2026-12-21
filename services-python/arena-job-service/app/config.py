"""arena-job-service 配置：数据归属 db_job / ES job_jd / Redis 采集队列。"""
from common.config import CommonSettings


class JobSettings(CommonSettings):
    service_name: str = "arena-job-service"
    service_port: int = 8001
    mysql_database: str = "db_job"


settings = JobSettings()

ES_INDEX = "job_jd"
