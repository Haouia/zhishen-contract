#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 干净环境检查（M4-1 / AC-DEL-001）
# 用法：bash scripts/clean-env-check.sh
# 检查：依赖（docker/jdk/uv）、端口、数据库初始化、服务健康；任一失败即退出非 0。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

fail=0
ok()  { echo "  [OK]   $1"; }
bad() { echo "  [FAIL] $1"; fail=1; }

echo "==> 依赖检查"
command -v docker >/dev/null 2>&1 && ok "docker" || bad "docker 未安装"
docker info >/dev/null 2>&1 && ok "docker daemon 运行中" || bad "docker daemon 未运行（启动 Docker Desktop）"
command -v java >/dev/null 2>&1 && ok "java" || bad "java 未安装（需 JDK 21）"
command -v uv >/dev/null 2>&1 && ok "uv" || bad "uv 未安装"

echo "==> 端口检查（3307 MySQL / 6379 Redis / 8080 Java / 8100 Python）"
for port in 3307 6379 8080 8100; do
  if (echo > /dev/tcp/127.0.0.1/$port) >/dev/null 2>&1; then
    ok "端口 $port 已监听"
  else
    bad "端口 $port 未监听"
  fi
done

echo "==> 数据库初始化检查"
if docker exec contract-review-mysql mysqladmin ping -h 127.0.0.1 --silent >/dev/null 2>&1; then
  table_count=$(docker exec -e MYSQL_PWD="${MYSQL_ROOT_PASSWORD:-contract_review_dev}" \
    contract-review-mysql mysql -uroot -N -s -e \
    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='contract_review' AND table_name='agent_run'" \
    2>/dev/null) || table_count="0"
  [ "${table_count:-0}" = "1" ] && ok "数据库已初始化（agent_run 表存在）" \
    || bad "数据库未初始化（先执行 bash scripts/dev-db-up.sh）"
else
  bad "MySQL 容器未运行（bash scripts/dev-db-up.sh）"
fi

echo "==> 服务健康检查"
curl -sf http://127.0.0.1:8100/internal/health >/dev/null 2>&1 \
  && ok "Python 服务健康（8100）" || bad "Python 服务未就绪（bash scripts/dev-up.sh）"
curl -sf http://127.0.0.1:8080/actuator/health >/dev/null 2>&1 \
  && ok "Java 服务健康（8080）" || bad "Java 服务未就绪（bash scripts/dev-up.sh）"

echo ""
if [ "$fail" -eq 0 ]; then
  echo "完成：干净环境检查 PASS"
else
  echo "完成：存在未满足项，请先修复（提示：bash scripts/dev-up.sh 启动依赖与服务）"
  exit 1
fi
