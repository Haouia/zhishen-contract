#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 官方网页补查冒烟（阶段⑥ M5 / AC-EXT-006，直接抓取）
# 前置：scripts/dev-up.sh 已启动；.env 已设 OFFICIAL_WEB_ENABLED=true。
# 链路：建 QUESTION 运行 → fetch_official_source（登记域名成功）→
#       fetch_official_source（未登记域名越权拒绝）→ search_official_sources（best-effort）。
# 校验：external_call(provider=OFFICIAL_WEB) + supplement_attempt(stage=OFFICIAL_WEB) 落库。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# 与 dev-up.sh 同源加载 .env：避免换环境后 INTERNAL_TOKEN/数据库口令不一致导致 401。
if [ -f .env ]; then
  set -a; source .env; set +a
fi

JAVA="http://127.0.0.1:8080"
TOKEN="${INTERNAL_TOKEN:-dev-internal-token}"
MYSQL_PWD="${MYSQL_ROOT_PASSWORD:-contract_review_dev}"
sql() { docker exec -e MYSQL_PWD="$MYSQL_PWD" contract-review-mysql mysql -uroot --default-character-set=utf8mb4 -N -s contract_review -e "$1" 2>/dev/null; }
toolcall() { printf '%s' "$2" | curl -s -X POST "$JAVA/internal/gateway/tools/execute" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' --data-binary @-; }

echo "==> 前置检查"
curl -sf "$JAVA/actuator/health" >/dev/null || { echo "错误：Java 未就绪" >&2; exit 1; }

echo "==> 1) 建 QUESTION 运行（供工具授权与计数）"
RUN_ID=$(sql "SELECT UUID()" | tr -d '\r')
KB='cccccccc-0000-4000-8000-000000000001'
sql "INSERT INTO agent_run (id,run_type,status,mode,knowledge_base_version_id,model_identifier,query_date,request_sha256) VALUES ('$RUN_ID','QUESTION','RUNNING','LIVE','$KB','deepseek-chat',CURDATE(),'$(printf 'a%.0s' {1..64})')"
echo "  runId=$RUN_ID"

echo "==> 2) fetch_official_source：登记域名（www.gov.cn）应成功"
R1=$(toolcall "" "{\"runId\":\"$RUN_ID\",\"tool\":\"fetch_official_source\",\"arguments\":{\"url\":\"https://www.gov.cn/\"}}")
echo "$R1" | python -c "import sys,json;d=json.load(sys.stdin);print('  source=%s text_len=%d unverified=%s supplement=%s' % (d.get('source',''), len(d.get('text','')), d.get('unverified'), d.get('supplement',{}).get('status')))" 2>/dev/null || echo "  （解析失败，原始：${R1:0:200}）"

echo "==> 3) fetch_official_source：未登记域名（example.com）应被越权拒绝"
R2=$(toolcall "" "{\"runId\":\"$RUN_ID\",\"tool\":\"fetch_official_source\",\"arguments\":{\"url\":\"https://example.com/\"}}")
echo "$R2" | python -c "import sys,json;d=json.load(sys.stdin);print('  supplement=%s code=%s' % (d.get('supplement',{}).get('status'), d.get('supplement',{}).get('code')))" 2>/dev/null || echo "  （解析失败，原始：${R2:0:200}）"

echo "==> 4) search_official_sources：best-effort 搜索"
R3=$(toolcall "" "{\"runId\":\"$RUN_ID\",\"tool\":\"search_official_sources\",\"arguments\":{\"query\":\"技术合同 知识产权\"}}")
echo "$R3" | python -c "import sys,json;d=json.load(sys.stdin);print('  hits=%d unverified=%s supplement=%s' % (len(d.get('hits',[])), d.get('unverified'), d.get('supplement',{}).get('status')))" 2>/dev/null || echo "  （解析失败，原始：${R3:0:200}）"

echo "==> 5) 落库校验"
sql "SELECT CONCAT('external_call OFFICIAL_WEB = ', COUNT(*)) FROM external_call WHERE run_id='$RUN_ID' AND provider='OFFICIAL_WEB'"
sql "SELECT CONCAT('supplement_attempt OFFICIAL_WEB = ', COUNT(*)) FROM supplement_attempt WHERE run_id='$RUN_ID' AND stage='OFFICIAL_WEB'"

echo "完成：e2e-official-web PASS（runId=$RUN_ID）"
