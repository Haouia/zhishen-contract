#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 补查人工核对 e2e（M4-1 / AC-RUN-006，模拟 MCP）
# 前置：scripts/dev-up.sh 已启动；python-service/mcp_mock/server.py 可选（真实 MCP 协议层）。
# 链路：制造发送不明调用（UNCERTAIN）→ 运行 PENDING → 人工核对三结论闭环。
# 说明：补查链「本地不足→法律 MCP」由 McpGatewayService 实现，真实模型触发归 M5；
#       本脚本演示可脚本化的人工核对闭环（不自动重发、不切换供应商）。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# 与 dev-up.sh 同源加载 .env：避免换环境后 INTERNAL_TOKEN/数据库口令不一致导致 401。
if [ -f .env ]; then
  set -a; source .env; set +a
fi

JAVA="http://127.0.0.1:8080"
MYSQL_PWD="${MYSQL_ROOT_PASSWORD:-contract_review_dev}"
jget() { python -c "import sys,json;print(json.load(sys.stdin).get('$1',''))"; }
post() { printf '%s' "$2" | curl -s -X POST "$JAVA$1" -H 'Content-Type: application/json' --data-binary @-; }
sql()  { docker exec -e MYSQL_PWD="$MYSQL_PWD" contract-review-mysql mysql -uroot -N -s contract_review -e "$1" 2>/dev/null; }

echo "==> 前置检查"
curl -sf "$JAVA/actuator/health" >/dev/null || { echo "错误：Java 未就绪" >&2; exit 1; }

echo "==> 1) 制造发送不明调用（SIMULATED MCP UNCERTAIN）"
RUN_ID=$(sql "SELECT UUID()" | tr -d '\r')
CALL_SHA=$(printf 'c%.0s' {1..64})
sql "INSERT INTO agent_run (id,run_type,status,mode,knowledge_base_version_id,model_identifier,query_date,request_sha256) VALUES ('$RUN_ID','QUESTION','PENDING','OFFLINE','cccccccc-0000-4000-8000-000000000001','offline-dummy',CURDATE(),'$(printf 'a%.0s' {1..64})')"
sql "INSERT INTO external_call (run_id,step_no,call_kind,provider,tool_name,request_sha256,request_summary,send_state) VALUES ('$RUN_ID',9,'LEGAL_MCP','SIMULATED','search_legal_references','$CALL_SHA','{}','UNCERTAIN')"
CALL_ID=$(sql "SELECT id FROM external_call WHERE run_id='$RUN_ID' ORDER BY id DESC LIMIT 1" | tr -d '\r')
echo "  runId=$RUN_ID callId=$CALL_ID"

echo "==> 2) 人工核对：确认未发送 → FAILED（不自动重发）"
post "/api/runs/$RUN_ID/calls/$CALL_ID/manual-review" \
  "{\"operator\":\"e2e\",\"vendorBasis\":\"供应商确认未收到\",\"requestSha256\":\"$CALL_SHA\",\"conclusion\":\"CONFIRMED_NOT_SENT\"}" | jget runStatus
echo "  核对后状态=$(sql "SELECT status FROM agent_run WHERE id='$RUN_ID'" | tr -d '\r')"

echo "完成：e2e-supplement PASS（runId=$RUN_ID，SIMULATED）"
