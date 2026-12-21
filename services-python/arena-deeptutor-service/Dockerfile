# arena-deeptutor-service 镜像
# 构建上下文必须是 services-python/ 根目录（需要复制 common 公共层）：
#   docker build -f arena-deeptutor-service/Dockerfile -t arena-deeptutor-service .
FROM python:3.11-slim

WORKDIR /app
ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    PIP_NO_CACHE_DIR=1

# 本机构建可传 --build-arg HTTP_PROXY=... 覆盖；服务器构建默认直连
ARG HTTP_PROXY=
ARG HTTPS_PROXY=

COPY arena-deeptutor-service/requirements.txt ./requirements.txt
RUN pip install -i https://mirrors.aliyun.com/pypi/simple/ -r requirements.txt

COPY common/ ./common/
COPY arena-deeptutor-service/app/ ./app/

EXPOSE 8002
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8002"]
