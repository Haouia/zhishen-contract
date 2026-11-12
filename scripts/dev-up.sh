#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 开发环境一键启动（阶段②验收：无密钥可启动，三者健康检查通过）
# 依赖：docker + JDK 21 + uv；用法：bash scripts/dev-up.sh
# 服务：MySQL(3307) + Redis(6379) + Java(8080) + Python(8100)

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [ -f .env ]; then
  set -a; source .env; set +a
fi

# 默认 profile 已改为 prod（部署口径）；本机开发必须显式指定 dev，否则会因缺少密钥拒绝启动
export SPRING_PROFILES_ACTIVE="${SPRING_PROFILES_ACTIVE:-dev}"
# Java 与 Python 共用同一内部网关令牌（Python→Java 反向调用鉴权）；两侧必须同源
export INTERNAL_TOKEN="${INTERNAL_TOKEN:-dev-internal-token}"
# Git Bash 路径转换：禁用后以 / 开头的环境变量值（如 MCP_ENDPOINT=/mcp-law-search-service）
# 不会被转成 C:/Program Files/Git/... 导致 URL 拼接错误（阶段⑥真实 MCP 接入依赖）。
export MSYS_NO_PATHCONV=1

echo "==> 启动依赖服务（MySQL + Redis）"
docker compose up -d mysql redis

echo "==> 等待 MySQL 就绪"
mysql_ready=0
for _ in $(seq 1 60); do
  if docker exec contract-review-mysql mysqladmin ping -h 127.0.0.1 --silent >/dev/null 2>&1; then
    mysql_ready=1
    break
  fi
  sleep 2
done
if [ "$mysql_ready" -ne 1 ]; then
  echo "错误：MySQL 未在 120 秒内就绪" >&2
  exit 1
fi

# Flyway baseline 风险前置检查：库中有业务表但缺 flyway_schema_history 时，
# baseline-on-migrate=true 会跳过 V1~V3。全新库必须先跑 dev-db-up.sh。
echo "==> 检查数据库已初始化（agent_run 表）"
MYSQL_ROOT_PASSWORD="${MYSQL_ROOT_PASSWORD:-contract_review_dev}"
table_count=$(docker exec -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" contract-review-mysql \
  mysql -uroot -N -s -e \
  "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='contract_review' AND table_name='agent_run'" \
  2>/dev/null) || table_count="0"
if [ "${table_count:-0}" != "1" ]; then
  echo "错误：数据库缺少业务表（agent_run）。请先执行 bash scripts/dev-db-up.sh 完成迁移。" >&2
  exit 1
fi

if [ ! -f backend/target/contract-review-backend-0.1.0.jar ]; then
  echo "==> 打包 Java 服务（跳过测试）"
  (cd backend && mvn -q package -DskipTests)
fi

echo "==> 安装 Python 依赖（含 rag 可选组：真实 bge 嵌入 + Chroma）"
# M2-2：显式安装 rag 组；未安装时 Embedder/Chroma 自动降级为字符计数嵌入/内存余弦，
# 且 knowledge_base_version.index_degraded=1，明确标识不冒充真实 bge 索引。
(cd python-service && uv sync --extra rag)

echo "==> 启动 Python 服务（127.0.0.1:8100）"
(cd python-service && nohup uv run uvicorn contract_service.api.main:app \
  --host 127.0.0.1 --port 8100 --app-dir . </dev/null > /tmp/contract-python.log 2>&1 &)

echo "==> 启动 Java 服务（127.0.0.1:8080）"
# Windows-ROOT：政务站用国产 CA 证书，JDK 默认 cacerts 不信任（PKIX path building failed）；
# 改用系统根证书库后官方网页抓取（阶段⑥ M5）才能正常 TLS 握手。
(cd backend && nohup java -Djavax.net.ssl.trustStoreType=Windows-ROOT \
  -jar target/contract-review-backend-0.1.0.jar \
  </dev/null > /tmp/contract-java.log 2>&1 &)

echo "==> 等待服务就绪并健康检查"
py_ok=0; java_ok=0
for _ in $(seq 1 45); do
  [ "$py_ok" -eq 0 ] && curl -sf http://127.0.0.1:8100/internal/health >/dev/null 2>&1 && py_ok=1
  [ "$java_ok" -eq 0 ] && curl -sf http://127.0.0.1:8080/actuator/health >/dev/null 2>&1 && java_ok=1
  [ "$py_ok" -eq 1 ] && [ "$java_ok" -eq 1 ] && break
  sleep 2
done

py_health=$(curl -sf http://127.0.0.1:8100/internal/health) || py_health="(不可达)"
java_health=$(curl -sf http://127.0.0.1:8080/actuator/health) || java_health="(不可达)"
echo "Python health: ${py_health}"
echo "Java health:   ${java_health}"
if [ "$py_ok" -ne 1 ] || [ "$java_ok" -ne 1 ]; then
  echo "错误：服务未在 90 秒内就绪（详见 /tmp/contract-python.log 与 /tmp/contract-java.log）" >&2
  exit 1
fi
echo "完成：三者健康检查通过（无密钥可启动）。"
