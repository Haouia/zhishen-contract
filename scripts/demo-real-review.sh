#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 真实 DeepSeek 审查演示（阶段⑥ M5，LIVE 真实出站）
# 前置：scripts/dev-up.sh 已启动；.env 已配 DEEPSEEK_API_KEY（真实模型）。
# 链路：导入示例合同 → 正文/主体确认 → 创建真实模型审查 → 等待 AWAITING_APPROVAL
#       → 打印五项判断与修改候选 → 提交决定（接受除 DELIVERY 外的候选）→ 生成新版本。
# 说明：真实出站按 token 计费（单次约 0.04 元），费用落 external_call。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# 与 dev-up.sh 同源加载 .env：避免换环境后 INTERNAL_TOKEN/数据库口令不一致导致 401。
if [ -f .env ]; then
  set -a; source .env; set +a
fi

JAVA="http://127.0.0.1:8080"
DEEPSEEK_PROFILE="aaaaaaaa-0000-4000-8000-000000000003"
CONTRACT='技术服务合同。
甲方：星辰科技有限公司。乙方：云图软件有限公司。
付款条件：甲方验收通过后视经营情况安排付款。
交付范围：乙方按附件一《需求清单》交付全部成果。
验收标准：以甲方单方满意为验收通过的唯一标准。
知识产权：本项目成果及乙方既有技术均归甲方所有。
责任限制：乙方对甲方因此产生的全部直接和间接损失承担赔偿责任。'

post() { printf '%s' "$2" | curl -s -X POST "$JAVA$1" -H 'Content-Type: application/json' --data-binary @-; }
pyget() { python -c "import sys,json;d=json.load(sys.stdin);print(d.get('$1',''))"; }

echo "==> 前置检查"
curl -sf "$JAVA/actuator/health" >/dev/null || { echo "错误：Java 未就绪" >&2; exit 1; }

echo "==> 1) 导入示例合同（含 4 处真实风险）"
# 合同含换行，用 Python 做 JSON 编码（避免非法 JSON）
IMP=$(printf '%s' "$CONTRACT" | python -c "import sys,json;print(json.dumps({'text':sys.stdin.read()}))" | \
      curl -s -X POST "$JAVA/api/contracts/import" -H 'Content-Type: application/json' --data-binary @-)
CONTRACT_ID=$(echo "$IMP" | pyget contractId)
VERSION_ID=$(echo "$IMP" | pyget versionId)
echo "  contractId=$CONTRACT_ID versionId=$VERSION_ID"

echo "==> 2) 正文 + 主体确认"
CONTENT_ID=$(post "/api/contracts/$CONTRACT_ID/versions/$VERSION_ID/confirmations" \
  '{"type":"CONTENT","confirmedBy":"demo"}' | pyget id)
PARTY_ID=$(post "/api/contracts/$CONTRACT_ID/versions/$VERSION_ID/confirmations" \
  '{"type":"PARTY","partyName":"乙方","partyRole":"SERVICE_PROVIDER","confirmedBy":"demo"}' | pyget id)

echo "==> 3) 创建真实 DeepSeek 审查（LIVE，真实出站）"
RUN_ID=$(post "/api/reviews" \
  "{\"contractVersionId\":\"$VERSION_ID\",\"contentConfirmationId\":\"$CONTENT_ID\",\"partyConfirmationId\":\"$PARTY_ID\",\"modelProfileId\":\"$DEEPSEEK_PROFILE\",\"idempotencyKey\":\"demo-real-$VERSION_ID\"}" | pyget runId)
echo "  runId=$RUN_ID"

echo "==> 4) 等待真实模型审查（多轮 tool_calls，约 30~90s）"
STATUS="RUNNING"
for _ in $(seq 1 90); do
  STATUS=$(curl -s "$JAVA/api/runs/$RUN_ID" | pyget status)
  echo "  状态=$STATUS"
  [ "$STATUS" = "AWAITING_APPROVAL" ] && break
  [ "$STATUS" = "FAILED" ] && { echo "错误：运行失败"; exit 1; }
  sleep 3
done
[ "$STATUS" = "AWAITING_APPROVAL" ] || { echo "错误：未在限时内进入 AWAITING_APPROVAL" >&2; exit 1; }

echo "==> 5) 五项判断与修改候选"
curl -s "$JAVA/api/reviews/$RUN_ID/result" | python -c "
import sys, json
d = json.load(sys.stdin)
for f in d.get('report', {}).get('findings', []):
    ev = ' | '.join(e['quote'] for e in f.get('evidence', []))
    print(f\"  [{f['rule_id']:10s}] {f['status']:8s} 依据={ev[:36]}\")
for r in d.get('revisions', []):
    print(f\"  候选 {r['candidateId']} [{r['ruleId']}] {r['operation']} -> {r['anchorBlockId']} (status={r['status']})\")
"

echo "==> 6) 提交决定（接受除 DELIVERY 外的候选，演示人工复核）"
# DELIVERY 为保守误报（附件一约定本身合理），演示人工剔除；其余 4 项真实风险接受。
ACCEPTED=$(curl -s "$JAVA/api/reviews/$RUN_ID/result" | python -c "
import sys, json
d = json.load(sys.stdin)
ids = [r['candidateId'] for r in d.get('revisions', []) if r.get('ruleId') != 'DELIVERY']
print(json.dumps(ids))
")
echo "  acceptedIds=$ACCEPTED"
DEC=$(post "/api/reviews/$RUN_ID/decision" "{\"acceptedIds\":$ACCEPTED,\"operator\":\"demo\"}")
echo "  决定结果：$(echo "$DEC" | python -c "import sys,json;d=json.load(sys.stdin);print('accepted=%s rejected=%s resultVersionId=%s' % (d.get('acceptedCount'), d.get('rejectedCount'), d.get('resultVersionId')))")"

echo "完成：demo-real-review PASS（runId=$RUN_ID，LIVE DeepSeek，已生成新版本）"
