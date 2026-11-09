#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 审查流程 e2e（M4-1 / AC-FLOW-001，OFFLINE 离线替身）
# 前置：scripts/dev-up.sh 已启动；datasets/dev/contracts/dev-01.docx 存在。
# 链路：导入 dev-01 → 正文/主体确认 → 创建审查（离线替身命中 dev-01 样本）→ 决定 → 完成。
# 全程 OFFLINE / offline-dummy，无真实模型/密钥。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

JAVA="http://127.0.0.1:8080"
CONTRACT="$ROOT_DIR/datasets/dev/contracts/dev-01.docx"
jget() { python -c "import sys,json;print(json.load(sys.stdin).get('$1',''))"; }
b64()  { python -c "import base64,sys;print(base64.b64encode(open(sys.argv[1],'rb').read()).decode())" "$1"; }

echo "==> 前置检查"
curl -sf "$JAVA/actuator/health" >/dev/null || { echo "错误：Java 未就绪" >&2; exit 1; }
[ -f "$CONTRACT" ] || { echo "错误：缺少 $CONTRACT" >&2; exit 1; }

echo "==> 1) 导入 dev-01（OFFLINE 离线样本）"
IMP=$(curl -sf -X POST "$JAVA/api/contracts/import" -H 'Content-Type: application/json' \
  -d "{\"filename\":\"dev-01.docx\",\"dataBase64\":\"$(b64 "$CONTRACT")\"}")
CONTRACT_ID=$(echo "$IMP" | jget contractId)
VERSION_ID=$(echo "$IMP" | jget versionId)
echo "  contractId=$CONTRACT_ID versionId=$VERSION_ID"

echo "==> 2) 正文 + 主体确认"
CONTENT_CONF=$(curl -sf -X POST "$JAVA/api/contracts/$CONTRACT_ID/versions/$VERSION_ID/confirmations" \
  -H 'Content-Type: application/json' -d '{"type":"CONTENT","confirmedBy":"e2e"}')
CONTENT_ID=$(echo "$CONTENT_CONF" | jget id)
PARTY_CONF=$(curl -sf -X POST "$JAVA/api/contracts/$CONTRACT_ID/versions/$VERSION_ID/confirmations" \
  -H 'Content-Type: application/json' \
  -d '{"type":"PARTY","partyName":"甲方","partyRole":"SERVICE_PROVIDER","confirmedBy":"e2e"}')
PARTY_ID=$(echo "$PARTY_CONF" | jget id)
echo "  contentConfirmationId=$CONTENT_ID partyConfirmationId=$PARTY_ID"

echo "==> 3) 创建审查运行（OFFLINE）"
RUN_ID=$(curl -sf -X POST "$JAVA/api/reviews" -H 'Content-Type: application/json' \
  -d "{\"contractVersionId\":\"$VERSION_ID\",\"contentConfirmationId\":\"$CONTENT_ID\",\"partyConfirmationId\":\"$PARTY_ID\",\"idempotencyKey\":\"e2e-review-$VERSION_ID\"}" | jget runId)
echo "  runId=$RUN_ID"

echo "==> 4) 等待进入 AWAITING_APPROVAL（离线替身生成候选）"
for _ in $(seq 1 60); do
  STATUS=$(curl -sf "$JAVA/api/runs/$RUN_ID" | jget status)
  echo "  状态=$STATUS"
  [ "$STATUS" = "AWAITING_APPROVAL" ] && break
  [ "$STATUS" = "FAILED" ] && { echo "错误：运行失败"; exit 1; }
  sleep 2
done
[ "$STATUS" = "AWAITING_APPROVAL" ] || { echo "错误：未在限时内进入 AWAITING_APPROVAL" >&2; exit 1; }

echo "==> 5) 提交修改决定（接受候选 rev-payment-1）"
curl -sf -X POST "$JAVA/api/reviews/$RUN_ID/decision" -H 'Content-Type: application/json' \
  -d '{"acceptedIds":["rev-payment-1"],"operator":"e2e"}' >/dev/null
STATUS=$(curl -sf "$JAVA/api/runs/$RUN_ID" | jget status)
echo "  决定后状态=$STATUS"

echo "==> 6) 审查结果"
curl -sf "$JAVA/api/reviews/$RUN_ID/result" | python -c \
  "import sys,json; d=json.load(sys.stdin); print('  五项：', [(f['rule_id'],f['status']) for f in d.get('findings',[])])"

echo "完成：e2e-review PASS（runId=$RUN_ID，OFFLINE）"
