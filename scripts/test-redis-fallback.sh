#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · Redis 检索缓存回退验证（阶段③ T3.1/T3.4 验收）
# 验证：Redis 可用时缓存读写正常；停 Redis 后直查回退，事实不变（不报错、不伪造）。
# 用法：bash scripts/test-redis-fallback.sh

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

echo "==> 启动 Redis（docker compose）"
docker compose up -d redis

echo "==> 等待 Redis 就绪"
redis_ready=0
for _ in $(seq 1 30); do
  if docker exec contract-review-redis redis-cli ping 2>/dev/null | grep -q PONG; then
    redis_ready=1
    break
  fi
  sleep 1
done
if [ "$redis_ready" -ne 1 ]; then
  echo "错误：Redis 未在 30 秒内就绪" >&2
  exit 1
fi

PY="uv run python"
cd python-service

echo "==> Redis 可用：缓存读写与五要素键隔离"
$PY - <<'PY'
from contract_service.rag.cache import RetrievalCache
cache = RetrievalCache(redis_url="redis://127.0.0.1:6379/0")
key = cache.key("付款", "kb", "kb-v1", [], 5, "bge-small-zh-v1.5", "v1")
cache.set(key, [{"docId": "c1", "score": 0.5}])
assert cache.get(key) == [{"docId": "c1", "score": 0.5}], "Redis 缓存读写失败"
assert cache.key("付款", "kb", "kb-v2", [], 5, "bge-small-zh-v1.5", "v1") != key, "版本隔离失效"
print("  Redis 缓存读写 + 键隔离 OK")
PY

echo "==> 停 Redis（模拟故障）"
docker compose stop redis

echo "==> Redis 不可用：回退直查，事实不变"
$PY - <<'PY'
from contract_service.rag.cache import RetrievalCache
cache = RetrievalCache(redis_url="redis://127.0.0.1:6379/0")
assert cache.get("retr:any") is None, "回退应返回 None（走直查）"
cache.set("retr:any", [{"docId": "c1", "score": 0.5}])  # 静默降级，不得抛异常
print("  Redis 不可用回退直查 OK")
PY

echo "==> 恢复 Redis"
docker compose up -d redis

echo "完成：test-redis-fallback PASS"
