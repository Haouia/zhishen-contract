# 智审合同 · Python 内部服务镜像（多阶段构建）
# 构建：docker build -t contract-review-python ./python-service
#   INSTALL_RAG=true（默认，2核4G 及以上）：安装 sentence-transformers + chromadb（真实 bge 检索）
#   INSTALL_RAG=false（2核2G）：跳过 rag 组，自动降级字符计数嵌入并写 index_degraded=1
#
# 依赖安装用 pip 直连阿里云 PyPI 镜像（容器内 uv sync 下载异常缓慢，pip 与 curl 同速）

FROM python:3.12-slim AS build
ENV PIP_NO_CACHE_DIR=1

ARG INSTALL_RAG=true
# PyPI 镜像源（国内部署加速；默认阿里云镜像，可构建时覆盖）
ARG PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple/

WORKDIR /app

# 依赖与 pyproject.toml [project] dependencies 保持一致
RUN pip install --target /app/deps -i "$PIP_INDEX_URL" \
      "fastapi>=0.115,<1" \
      "uvicorn[standard]>=0.34,<1" \
      "langgraph>=1.0,<2" \
      "langgraph-checkpoint-sqlite>=3,<4" \
      "pydantic>=2.10,<3" \
      "httpx>=0.28,<1" \
      "python-docx>=1.2,<2" \
      "pypdf>=6,<7" \
      "jieba>=0.42,<1" \
      "redis>=5,<6" \
      "mcp>=1.8,<2"

# rag 可选组（2核4G 及以上；真实 bge 检索）
RUN if [ "$INSTALL_RAG" = "true" ]; then \
      pip install --target /app/deps -i "$PIP_INDEX_URL" "sentence-transformers>=3,<5" "chromadb>=0.5,<2"; \
    fi

COPY contract_service ./contract_service
COPY uvicorn-logging.json ./uvicorn-logging.json


FROM python:3.12-slim AS runtime

RUN sed -i 's|deb.debian.org|mirrors.aliyun.com|g' /etc/apt/sources.list.d/debian.sources 2>/dev/null || true; \
    sed -i 's|deb.debian.org|mirrors.aliyun.com|g' /etc/apt/sources.list 2>/dev/null || true; \
    apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --uid 10001 --create-home --shell /usr/sbin/nologin appuser

WORKDIR /app
COPY --from=build /app/deps /app/deps
COPY --from=build /app/contract_service /app/contract_service
COPY --from=build /app/uvicorn-logging.json /app/uvicorn-logging.json

# 持久化目录（compose 挂卷）：Chroma 索引 / LangGraph 检查点 / 日志
RUN mkdir -p /app/data/chroma /app/data/checkpoints /app/logs \
 && chown -R appuser:appuser /app
USER appuser

ENV PYTHONPATH=/app/deps \
    PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    CHROMA_DIR=/app/data/chroma \
    CHECKPOINT_DIR=/app/data/checkpoints \
    REDIS_URL=redis://redis:6379/0 \
    JAVA_GATEWAY_URL=http://java:8080

EXPOSE 8100

# 单 worker：LangGraph 检查点与嵌入模型是进程内单例，多 worker 会各建一份
CMD ["python", "-m", "uvicorn", "contract_service.api.main:app", "--app-dir", "/app", \
     "--host", "0.0.0.0", "--port", "8100", "--workers", "1", \
     "--log-config", "/app/uvicorn-logging.json"]
