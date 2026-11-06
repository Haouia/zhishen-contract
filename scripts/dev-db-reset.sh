#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 开发数据库重置（危险，仅限本机开发）
# 会删除整个 contract_review 数据库，然后从空库重放全部迁移。
# 用法：bash scripts/dev-db-reset.sh

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [ -f .env ]; then
  set -a; source .env; set +a
fi

MYSQL_ROOT_PASSWORD="${MYSQL_ROOT_PASSWORD:-contract_review_dev}"
CONTAINER="contract-review-mysql"

echo "警告：即将删除 contract_review 数据库全部数据（仅限本机开发）。"
docker exec -i "$CONTAINER" mysql -uroot -p"$MYSQL_ROOT_PASSWORD" \
  --default-character-set=utf8mb4 < SQL/tools/90_drop_all_dev.sql

echo "==> 从空库重放迁移"
bash "$ROOT_DIR/scripts/dev-db-up.sh"
