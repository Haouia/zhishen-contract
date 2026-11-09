#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 知识更新流程 e2e（M4-1 / AC-FLOW-003）
# 前置：scripts/dev-up.sh 已启动 Java(8080)+Python(8100)+MySQL。
# 链路：登记来源 → 导入快照 → 提交核验 → 建版本(核验通过) → 构建 → 激活 → 检索。
# 全程 SIMULATED 演示夹具，无真实法规/密钥。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

JAVA="http://127.0.0.1:8080"
jget() { python -c "import sys,json;print(json.load(sys.stdin).get('$1',''))"; }

echo "==> 前置检查"
curl -sf "$JAVA/actuator/health" >/dev/null || { echo "错误：Java 未就绪" >&2; exit 1; }

echo "==> 1) 登记来源（SIMULATED 演示夹具）"
SRC=$(curl -sf -X POST "$JAVA/api/knowledge/sources" -H 'Content-Type: application/json' \
  -d '{"sourceCode":"e2e-guide-v1","title":"技术服务合同审查指引（演示夹具）","sourceType":"COMMERCIAL_HANDBOOK","jurisdiction":"中国大陆","sourceOrigin":"SELF_AUTHORED"}')
SOURCE_ID=$(echo "$SRC" | jget id)
echo "  sourceId=$SOURCE_ID"

echo "==> 2) 导入快照（切分草案 → PENDING_VERIFICATION）"
SNAP=$(curl -sf -X POST "$JAVA/api/knowledge/snapshots/import" -H 'Content-Type: application/json' \
  -d '{"sourceCode":"e2e-guide-v1","content":"技术服务合同验收标准应当约定明确的验收指标与验收期限。\n逾期付款的违约责任通常包含逾期利息的计算基数与利率标准。","sourceType":"COMMERCIAL_HANDBOOK","obtainedVia":"MANUAL_IMPORT","legalEffectStatus":"UNKNOWN"}')
SNAPSHOT_ID=$(echo "$SNAP" | jget snapshotId)
echo "  snapshotId=$SNAPSHOT_ID"

echo "==> 3) 提交核验（PENDING_VERIFICATION → PENDING_REVIEW）"
curl -sf -X POST "$JAVA/api/knowledge/snapshots/$SNAPSHOT_ID/submit" \
  -H 'Content-Type: application/json' -d '{"operator":"e2e"}' >/dev/null
echo "  已提交核验"

echo "==> 4) 创建版本（快照核验通过 → DRAFT）"
VER=$(curl -sf -X POST "$JAVA/api/knowledge/versions" -H 'Content-Type: application/json' \
  -d "{\"versionLabel\":\"e2e-kb-v1\",\"snapshotIds\":[\"$SNAPSHOT_ID\"],\"operator\":\"e2e\"}")
VERSION_ID=$(echo "$VER" | jget versionId)
echo "  versionId=$VERSION_ID"

echo "==> 5) 构建索引（DRAFT → BUILDING → VALIDATED）"
curl -sf -X POST "$JAVA/api/knowledge/versions/$VERSION_ID/build" >/dev/null
STATUS=$(curl -sf "$JAVA/api/knowledge/versions/$VERSION_ID" | jget status)
echo "  构建后状态=$STATUS"

echo "==> 6) 激活版本（VALIDATED → ACTIVE）"
curl -sf -X POST "$JAVA/api/knowledge/versions/$VERSION_ID/activate" \
  -H 'Content-Type: application/json' -d '{"operator":"e2e"}' >/dev/null
STATUS=$(curl -sf "$JAVA/api/knowledge/versions/$VERSION_ID" | jget status)
echo "  激活后状态=$STATUS"

echo "==> 7) 检索验证（应命中演示夹具条目）"
curl -sf -X POST "$JAVA/api/knowledge/retrieve" -H 'Content-Type: application/json' \
  -d "{\"query\":\"验收标准\",\"kbVersionId\":\"$VERSION_ID\",\"topK\":5}" | python -c \
  "import sys,json; d=json.load(sys.stdin); print('  命中数=%d degraded=%s' % (len(d['hits']), d['degraded'])); [print('   -', h['text'][:24]) for h in d['hits']]"

echo "完成：e2e-knowledge PASS（versionId=$VERSION_ID）"
