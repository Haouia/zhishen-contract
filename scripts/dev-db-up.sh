#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 开发数据库启动与迁移
# 依赖：docker + docker compose（无需宿主 mysql 客户端）
# 用法：bash scripts/dev-db-up.sh
# 完成后期望输出：overall=PASS, total_violations=0

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [ -f .env ]; then
  set -a; source .env; set +a
fi

MYSQL_ROOT_PASSWORD="${MYSQL_ROOT_PASSWORD:-contract_review_dev}"
MYSQL_PORT="${MYSQL_PORT:-3307}"
CONTAINER="contract-review-mysql"

echo "==> 启动 MySQL 8.0.26（宿主端口 ${MYSQL_PORT}）"
docker compose up -d mysql

echo "==> 等待 MySQL 就绪"
ready=0
for _ in $(seq 1 60); do
  if docker exec "$CONTAINER" mysqladmin ping -h 127.0.0.1 --silent >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 2
done
if [ "$ready" -ne 1 ]; then
  echo "错误：MySQL 未在 120 秒内就绪" >&2
  exit 1
fi

run_sql() {
  local file="$1"
  local db="${2:-}"
  echo "==> 执行 ${file}"
  # 密码经 MYSQL_PWD 环境变量传入，避免出现在进程 argv / ps 输出中
  if [ -n "$db" ]; then
    docker exec -i -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" "$CONTAINER" mysql -uroot \
      --default-character-set=utf8mb4 "$db" < "$file"
  else
    docker exec -i -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" "$CONTAINER" mysql -uroot \
      --default-character-set=utf8mb4 < "$file"
  fi
}

run_sql SQL/00_create_database.sql
run_sql SQL/migrations/V1__init_schema.sql contract_review
run_sql SQL/migrations/V2__reference_data.sql contract_review
run_sql SQL/migrations/V3__reporting_views.sql contract_review
run_sql SQL/migrations/V4__run_queue_sequence.sql contract_review

echo "==> 一致性巡检（期望 overall=PASS, total_violations=0）"
run_sql SQL/tools/91_verify_data.sql contract_review

echo "完成：数据库已就绪并通过巡检。"
