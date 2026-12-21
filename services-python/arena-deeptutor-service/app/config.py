"""arena-deeptutor-service 配置：数据归属 db_tutor / ES learning_doc / OSS。"""
from common.config import CommonSettings


class TutorSettings(CommonSettings):
    service_name: str = "arena-deeptutor-service"
    service_port: int = 8002
    mysql_database: str = "db_tutor"

    # 服务间同步调用（REST，透传 X-Trace-Id / X-User-Id）
    job_service_url: str = "http://localhost:8001"

    # 学习流最大补弱轮数（防死循环）
    lesson_max_rounds: int = 3
    lesson_pass_score: int = 60


settings = TutorSettings()

ES_INDEX = "learning_doc"
