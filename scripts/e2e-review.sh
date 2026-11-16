#!/usr/bin/env bash
set -euo pipefail
export PYTHONUTF8=1

# 智审合同 · 审查流程 e2e（M4-1 / AC-FLOW-001，OFFLINE 离线替身）
# 前置：scripts/dev-up.sh 已启动；datasets/dev/contracts/dev-01.docx 存在。
# 链路：导入 dev-01 → 正文/主体确认 → 创建审查（离线替身命中 dev-01 样本）→ 决定 → 完成。
# 全程 OFFLINE / offline-dummy，无真实模型/密钥。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

JAVA="${JAVA_URL:-http://127.0.0.1:8080}"
CONTRACT="$ROOT_DIR/datasets/dev/contracts/dev-01.docx"
jget() { python -c 'import sys,json; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }
post() { printf '%s' "$2" | curl -fsS -X POST "$JAVA$1" -H 'Content-Type: application/json' --data-binary @-; }
b64()  { python -c "import base64,sys;print(base64.b64encode(open(sys.argv[1],'rb').read()).decode())" "$1"; }

echo "==> 前置检查"
curl -fsS "$JAVA/api/knowledge/versions" >/dev/null || { echo "错误：Java 未就绪" >&2; exit 1; }
[ -f "$CONTRACT" ] || { echo "错误：缺少 $CONTRACT" >&2; exit 1; }

echo "==> 1) 导入 dev-01（OFFLINE 离线样本）"
IMP=$(post "/api/contracts/import" "{\"filename\":\"dev-01.docx\",\"dataBase64\":\"$(b64 "$CONTRACT")\"}")
CONTRACT_ID=$(echo "$IMP" | jget contractId)
VERSION_ID=$(echo "$IMP" | jget versionId)
echo "  contractId=$CONTRACT_ID versionId=$VERSION_ID"

echo "==> 2) 正文 + 主体确认"
CONTENT_ID=$(post "/api/contracts/$CONTRACT_ID/versions/$VERSION_ID/confirmations" \
  '{"type":"CONTENT","confirmedBy":"e2e"}' | jget id)
PARTY_ID=$(post "/api/contracts/$CONTRACT_ID/versions/$VERSION_ID/confirmations" \
  '{"type":"PARTY","partyName":"甲方","partyRole":"SERVICE_PROVIDER","confirmedBy":"e2e"}' | jget id)
echo "  contentConfirmationId=$CONTENT_ID partyConfirmationId=$PARTY_ID"

echo "==> 3) 创建审查运行（OFFLINE）"
RUN_ID=$(post "/api/reviews" \
  "{\"contractVersionId\":\"$VERSION_ID\",\"contentConfirmationId\":\"$CONTENT_ID\",\"partyConfirmationId\":\"$PARTY_ID\",\"idempotencyKey\":\"e2e-review-$VERSION_ID\"}" | jget runId)
echo "  runId=$RUN_ID"

echo "==> 4) 等待进入 AWAITING_APPROVAL（离线替身生成候选）"
for _ in $(seq 1 60); do
  STATUS=$(curl -fsS "$JAVA/api/runs/$RUN_ID" | jget status)
  echo "  状态=$STATUS"
  [ "$STATUS" = "AWAITING_APPROVAL" ] && break
  case "$STATUS" in FAILED|PENDING) echo "错误：运行状态=$STATUS" >&2; exit 1 ;; esac
  sleep 2
done
[ "$STATUS" = "AWAITING_APPROVAL" ] || { echo "错误：未在限时内进入 AWAITING_APPROVAL" >&2; exit 1; }

echo "==> 5) 提交修改决定（接受候选 rev-payment-1）"
RESULT_VERSION_ID=$(post "/api/reviews/$RUN_ID/decision" \
  '{"acceptedIds":["rev-payment-1"],"operator":"e2e"}' | jget resultVersionId)
[ -n "$RESULT_VERSION_ID" ] || { echo "错误：审批没有生成子版本" >&2; exit 1; }
STATUS=$(curl -fsS "$JAVA/api/runs/$RUN_ID" | jget status)
[ "$STATUS" = "COMPLETED" ] || { echo "错误：决定后状态=$STATUS" >&2; exit 1; }

echo "==> 6) 审查结果（五项）"
curl -fsS "$JAVA/api/reviews/$RUN_ID/result" | python -c '
import json, sys
report = json.load(sys.stdin)
findings = report["report"]["findings"]
rules = {item["rule_id"]: item["status"] for item in findings}
if report["status"] != "COMPLETED" or len(findings) != 5 or len(rules) != 5 or rules.get("PAYMENT") != "RISK":
    sys.exit("错误：审查终态或五项结果与样本预期不符")
print("  COMPLETED", rules)
'

echo "完成：e2e-review PASS（runId=$RUN_ID，OFFLINE）"
