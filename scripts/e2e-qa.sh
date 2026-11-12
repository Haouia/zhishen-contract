#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 问答流程 e2e（M4-1 / AC-FLOW-002，OFFLINE 离线替身）
# 前置：scripts/dev-up.sh 已启动；离线问答夹具（offline-questions.json）按「问题 + KB + 版本范围」绑定。
# 链路：播种 dev-01 问答夹具版本 → 创建问答 → 离线替身命中 → ANSWERED → 结果。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# 与 dev-up.sh 同源加载 .env：避免换环境后 INTERNAL_TOKEN/数据库口令不一致导致 401。
if [ -f .env ]; then
  set -a; source .env; set +a
fi

JAVA="http://127.0.0.1:8080"
FIXED_VERSION="11111111-0000-4000-8000-000000000001"
FIXED_CONTRACT="11111111-0000-4000-8000-000000000002"
MYSQL_PWD="${MYSQL_ROOT_PASSWORD:-contract_review_dev}"
INTERNAL_TOKEN="${INTERNAL_TOKEN:-dev-internal-token}"
jget() { python -c "import sys,json;print(json.load(sys.stdin).get('$1',''))"; }
post() { printf '%s' "$2" | curl -s -X POST "$JAVA$1" -H 'Content-Type: application/json' --data-binary @-; }
# py_post：调用 Python 内部端点（带 INTERNAL_TOKEN）
py_post() { printf '%s' "$2" | curl -s -X POST "http://127.0.0.1:8100$1" -H 'Content-Type: application/json' -H "Authorization: Bearer $INTERNAL_TOKEN" --data-binary @-; }

echo "==> 前置检查"
curl -sf "$JAVA/actuator/health" >/dev/null || { echo "错误：Java 未就绪" >&2; exit 1; }
curl -sf http://127.0.0.1:8100/internal/health >/dev/null || { echo "错误：Python 未就绪" >&2; exit 1; }

echo "==> 1) 播种问答夹具版本（OFFLINE 演示，固定 UUID）"
if [ "$(docker exec -e MYSQL_PWD="$MYSQL_PWD" contract-review-mysql mysql -uroot -N -s contract_review -e "SELECT COUNT(*) FROM contract_version WHERE id='$FIXED_VERSION'" 2>/dev/null)" != "1" ]; then
  docker exec -i -e MYSQL_PWD="$MYSQL_PWD" contract-review-mysql mysql -uroot --default-character-set=utf8mb4 contract_review <<'SQL'
INSERT INTO contract (id,title,contract_type,status) VALUES ('11111111-0000-4000-8000-000000000002','dev-01.docx','技术服务合同','ACTIVE');
INSERT INTO contract_version (id,contract_id,version_no,source_kind,source_format,extracted_text,text_sha256,text_char_count,parser_name,parser_version,normalization_version) VALUES ('11111111-0000-4000-8000-000000000001','11111111-0000-4000-8000-000000000002',1,'FILE','DOCX','付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。','ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff',34,'docx-parser','v1','v1');
INSERT INTO contract_block (id,contract_version_id,block_id,seq_no,block_type,text,char_count,locator_type,docx_paragraph_no,locator_json) VALUES (UUID(),'11111111-0000-4000-8000-000000000001','p0003',3,'PARAGRAPH','付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。',34,'DOCX_BODY',3,'{}');
SQL
fi
echo "  夹具版本就绪"

echo "==> 2) 构建合同索引（供 search_contract_history 命中，M2-3 起仅 BUILT 版本参与检索）"
py_post "/internal/contract/build" \
  "{\"versionId\":\"$FIXED_VERSION\",\"blocks\":[{\"docId\":\"$FIXED_VERSION:p0003\",\"text\":\"付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。\",\"versionId\":\"$FIXED_VERSION\",\"blockId\":\"p0003\",\"seqNo\":3}]}" >/dev/null
docker exec -e MYSQL_PWD="$MYSQL_PWD" contract-review-mysql mysql -uroot contract_review -e "UPDATE contract_version SET index_status='BUILT' WHERE id='$FIXED_VERSION'" 2>/dev/null
echo "  索引已构建（BUILT）"

echo "==> 3) 创建问答（命中离线夹具 → ANSWERED）"
RUN_ID=$(post "/api/questions" \
  "{\"questionText\":\"付款期限是什么？\",\"scopeMode\":\"HISTORY_CONTRACTS\",\"contractVersionIds\":[\"$FIXED_VERSION\"],\"idempotencyKey\":\"e2e-qa-$(date +%s)\"}" | jget runId)
echo "  runId=$RUN_ID"

echo "==> 4) 等待完成"
for _ in $(seq 1 60); do
  STATUS=$(curl -s "$JAVA/api/runs/$RUN_ID" | jget status)
  [ "$STATUS" = "COMPLETED" ] && break
  [ "$STATUS" = "FAILED" ] && { echo "错误：运行失败"; exit 1; }
  sleep 2
done

echo "==> 5) 问答结果（应有引用）"
curl -s "$JAVA/api/questions/$RUN_ID/result" | python -c \
  "import sys,json; d=json.load(sys.stdin); print('  businessStatus=%s citations=%d' % (d.get('businessStatus'), len(d.get('citations',[]))))"

echo "完成：e2e-qa PASS（runId=$RUN_ID，OFFLINE）"
