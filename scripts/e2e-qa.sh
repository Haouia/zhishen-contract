#!/usr/bin/env bash
set -euo pipefail
export PYTHONUTF8=1

# 智审合同 · 问答流程 e2e（M4-1 / AC-FLOW-002，OFFLINE 离线替身）
# 链路：导入 dev-01 → 对当前版本提问 → 验证 ANSWERED 和 INSUFFICIENT。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

JAVA="${JAVA_URL:-http://127.0.0.1:8080}"
CONTRACT="$ROOT_DIR/datasets/dev/contracts/dev-01.docx"
jget() { python -c 'import sys,json; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }
post() { printf '%s' "$2" | curl -fsS -X POST "$JAVA$1" -H 'Content-Type: application/json' --data-binary @-; }
b64() { python -c "import base64,sys;print(base64.b64encode(open(sys.argv[1],'rb').read()).decode())" "$1"; }

echo "==> 前置检查"
curl -fsS "$JAVA/api/knowledge/versions" >/dev/null || { echo "错误：Java 未就绪" >&2; exit 1; }
[ -f "$CONTRACT" ] || { echo "错误：缺少 $CONTRACT" >&2; exit 1; }

VERSION_ID=$(post "/api/contracts/import" \
  "{\"filename\":\"dev-01.docx\",\"dataBase64\":\"$(b64 "$CONTRACT")\"}" | jget versionId)

check_question() {
  local question="$1" expected="$2" run_id status
  run_id=$(post "/api/questions" \
    "{\"questionText\":\"$question\",\"scopeMode\":\"CURRENT_CONTRACT\",\"contractVersionIds\":[\"$VERSION_ID\"],\"idempotencyKey\":\"e2e-qa-$VERSION_ID-$expected\"}" | jget runId)
  for _ in $(seq 1 60); do
    status=$(curl -fsS "$JAVA/api/runs/$run_id" | jget status)
    [ "$status" = "COMPLETED" ] && break
    case "$status" in FAILED|PENDING) echo "错误：问答状态=$status" >&2; exit 1 ;; esac
    sleep 2
  done
  [ "$status" = "COMPLETED" ] || { echo "错误：问答未在限时内完成" >&2; exit 1; }
  curl -fsS "$JAVA/api/questions/$run_id/result" | python -c '
import json, sys
result = json.load(sys.stdin)
expected = sys.argv[1]
citations = result["citations"]
if result["businessStatus"] != expected or bool(citations) != (expected == "ANSWERED"):
    sys.exit("错误：问答业务状态或引用与样本预期不符")
print("  businessStatus=%s citations=%d" % (expected, len(citations)))
' "$expected"
}

check_question "付款期限是什么？" ANSWERED
check_question "合同约定了哪些知识产权许可方式？" INSUFFICIENT
echo "完成：e2e-qa PASS（OFFLINE）"
