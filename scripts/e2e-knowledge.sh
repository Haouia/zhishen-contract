#!/usr/bin/env bash
set -euo pipefail
export PYTHONUTF8=1

# 智审合同 · 知识更新流程 e2e（M4-1 / AC-FLOW-003）
# 前置：scripts/dev-up.sh 已启动 Java(8080)+Python(8100)+MySQL。
# 链路：登记来源 → 导入快照 → 提交核验 → 建版本(核验通过) → 构建 → 激活 → 检索。
# 全程 SIMULATED 演示夹具，无真实法规/密钥。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

JAVA="${JAVA_URL:-http://127.0.0.1:8080}"
# 每次运行唯一化，避免重复运行时的唯一键冲突
RUN_TAG="$(date +%s)-$$"
SOURCE_CODE="e2e-guide-$RUN_TAG"
VERSION_LABEL="e2e-kb-$RUN_TAG"
# jget：从 stdin 读 JSON 取字段（字段名为 ASCII）
jget() { python -c 'import sys,json; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }
# post：经 stdin 直传 UTF-8 字节，避免 Windows curl -d 中文乱码
post() { printf '%s' "$2" | curl -fsS -X POST "$JAVA$1" -H 'Content-Type: application/json' --data-binary @-; }

echo "==> 前置检查"
curl -fsS "$JAVA/api/knowledge/versions" >/dev/null || { echo "错误：Java 未就绪" >&2; exit 1; }

echo "==> 1) 登记来源（SIMULATED 演示夹具）"
SOURCE_ID=$(post "/api/knowledge/sources" \
  "{\"sourceCode\":\"$SOURCE_CODE\",\"title\":\"技术服务合同审查指引（演示夹具）\",\"sourceType\":\"COMMERCIAL_HANDBOOK\",\"jurisdiction\":\"中国大陆\",\"sourceOrigin\":\"SELF_AUTHORED\"}" | jget sourceId)
echo "  sourceId=$SOURCE_ID"

echo "==> 2) 导入快照（切分草案 → PENDING_VERIFICATION）"
SNAPSHOT_ID=$(post "/api/knowledge/snapshots/import" \
  "{\"sourceCode\":\"$SOURCE_CODE\",\"content\":\"技术服务合同验收标准应当约定明确的验收指标与验收期限。\n逾期付款的违约责任通常包含逾期利息的计算基数与利率标准。演示编号 $RUN_TAG。\",\"sourceType\":\"COMMERCIAL_HANDBOOK\",\"obtainedVia\":\"MANUAL_IMPORT\",\"legalEffectStatus\":\"UNKNOWN\"}" | jget snapshotId)
echo "  snapshotId=$SNAPSHOT_ID"

echo "==> 3) 提交核验（PENDING_VERIFICATION → PENDING_REVIEW）"
STATUS=$(post "/api/knowledge/snapshots/$SNAPSHOT_ID/submit" '{"operator":"e2e"}' | jget publishStatus)
[ "$STATUS" = "PENDING_REVIEW" ] || { echo "错误：提交后状态=$STATUS" >&2; exit 1; }

echo "==> 4) 创建版本（快照核验通过 → DRAFT）"
VERSION_ID=$(post "/api/knowledge/versions" \
  "{\"versionLabel\":\"$VERSION_LABEL\",\"snapshotIds\":[\"$SNAPSHOT_ID\"],\"operator\":\"e2e\"}" | jget versionId)
echo "  versionId=$VERSION_ID"

echo "==> 5) 构建索引（DRAFT → BUILDING → VALIDATED）"
STATUS=$(post "/api/knowledge/versions/$VERSION_ID/build" '{}' | jget status)
[ "$STATUS" = "VALIDATED" ] || { echo "错误：构建后状态=$STATUS" >&2; exit 1; }

echo "==> 6) 激活版本（VALIDATED → ACTIVE）"
STATUS=$(post "/api/knowledge/versions/$VERSION_ID/activate" '{"operator":"e2e"}' | jget status)
[ "$STATUS" = "ACTIVE" ] || { echo "错误：激活后状态=$STATUS" >&2; exit 1; }

echo "==> 7) 检索验证（应命中演示夹具条目）"
post "/api/knowledge/retrieve" \
  "{\"query\":\"验收标准\",\"kbVersionId\":\"$VERSION_ID\",\"topK\":5}" | python -c '
import json, sys
result = json.load(sys.stdin)
if not result["hits"]:
    sys.exit("错误：未检索到本次发布的资料")
print("  hits=%d degraded=%s" % (len(result["hits"]), result["degraded"]))
'

echo "完成：e2e-knowledge PASS（versionId=$VERSION_ID）"
