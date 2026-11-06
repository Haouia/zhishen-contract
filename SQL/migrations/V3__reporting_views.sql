-- ============================================================================
-- 智审合同 MySQL 数据库
-- V3：查询视图
--
-- 视图只读，不替代业务表；用于任务审计、人工核对入口和演示证据复核。
-- 注意：视图不输出合同正文、资料全文或密钥。
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+00:00';

-- ----------------------------------------------------------------------------
-- 当前有效知识库版本
-- ----------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_active_knowledge_base AS
SELECT
    kb.id                    AS kb_version_id,
    kb.version_label,
    kb.embedding_model,
    kb.embedding_model_version,
    kb.snapshot_count,
    kb.chunk_count,
    kb.chroma_collection,
    kb.index_built_at,
    kb.activated_at,
    kb.activated_by,
    (SELECT COUNT(*) FROM knowledge_base_version_item i
      WHERE i.kb_version_id = kb.id) AS member_count,
    (SELECT MAX(i.included_at) FROM knowledge_base_version_item i
      WHERE i.kb_version_id = kb.id) AS last_member_added_at
FROM knowledge_base_version kb
WHERE kb.status = 'ACTIVE';

-- ----------------------------------------------------------------------------
-- 任务总览：P06 历史记录与运行审计的主入口
-- ----------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_run_overview AS
SELECT
    r.id                    AS run_id,
    r.run_type,
    r.status                AS run_status,
    r.mode,
    r.contract_version_id,
    cv.version_no           AS contract_version_no,
    c.id                    AS contract_id,
    c.title                 AS contract_title,
    r.knowledge_base_version_id,
    kb.version_label        AS kb_version_label,
    r.review_rule_version_id,
    rrv.version_label       AS rule_version_label,
    r.model_identifier,
    r.query_date,
    r.model_rounds,
    r.tool_calls,
    r.elapsed_ms,
    r.cost_known,
    r.cost_estimate_micro,
    r.cost_currency,
    r.error_code,
    r.error_message,
    r.created_at,
    r.started_at,
    r.finished_at,
    rv.validation_status    AS review_validation_status,
    rv.full_text_covered,
    qr.business_status      AS question_business_status,
    qr.supplement_status    AS question_supplement_status,
    qr.validation_status    AS question_validation_status
FROM agent_run r
LEFT JOIN contract_version cv      ON cv.id = r.contract_version_id
LEFT JOIN contract c               ON c.id = cv.contract_id
LEFT JOIN knowledge_base_version kb ON kb.id = r.knowledge_base_version_id
LEFT JOIN review_rule_version rrv  ON rrv.id = r.review_rule_version_id
LEFT JOIN review_result rv         ON rv.run_id = r.id
LEFT JOIN question_result qr       ON qr.run_id = r.id;

-- ----------------------------------------------------------------------------
-- 等待人工确认的审查任务
-- ----------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_review_awaiting_decision AS
SELECT
    r.id                    AS run_id,
    r.contract_version_id,
    c.title                 AS contract_title,
    rr.id                   AS review_result_id,
    COUNT(rev.id)           AS candidate_count,
    SUM(CASE WHEN rev.status = 'INVALIDATED' THEN 1 ELSE 0 END) AS invalidated_count,
    r.created_at
FROM agent_run r
JOIN contract_version cv    ON cv.id = r.contract_version_id
JOIN contract c             ON c.id = cv.contract_id
JOIN review_result rr       ON rr.run_id = r.id
LEFT JOIN review_revision rev ON rev.review_result_id = rr.id
WHERE r.status = 'AWAITING_APPROVAL'
GROUP BY r.id, r.contract_version_id, c.title, rr.id, r.created_at;

-- ----------------------------------------------------------------------------
-- 需要人工核对的外部调用
--   发送结果不明或仍处于 SENDING，且尚无“已确认成功/未发送”的人工结论。
-- ----------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_external_calls_needing_attention AS
SELECT
    ec.id                   AS call_id,
    ec.run_id,
    ec.step_no,
    ec.call_kind,
    ec.provider,
    ec.tool_name,
    ec.send_state,
    ec.request_sha256,
    ec.provider_request_id,
    ec.created_at,
    ec.sent_at,
    (SELECT mr.conclusion
       FROM manual_call_review mr
      WHERE mr.call_id = ec.id
      ORDER BY mr.reviewed_at DESC, mr.id DESC
      LIMIT 1)              AS latest_conclusion,
    (SELECT COUNT(*) FROM manual_call_review mr2
      WHERE mr2.call_id = ec.id) AS review_count
FROM external_call ec
WHERE ec.send_state IN ('UNCERTAIN', 'SENDING')
  AND NOT EXISTS (
      SELECT 1
        FROM manual_call_review mr3
       WHERE mr3.call_id = ec.id
         AND mr3.conclusion IN ('CONFIRMED_DONE', 'CONFIRMED_NOT_SENT')
  );

-- ----------------------------------------------------------------------------
-- 已发布知识资料
--   发布状态与法律效力状态分列展示，不合并。
-- ----------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_published_knowledge AS
SELECT
    s.id                    AS snapshot_id,
    s.source_id,
    ks.source_code,
    ks.title                AS source_title,
    s.version_label,
    s.title,
    s.source_url,
    s.publish_status,
    s.legal_effect_status,
    s.legal_effect_source,
    s.issuing_authority,
    s.issue_date,
    s.effective_date,
    s.verified_at,
    s.verified_by,
    s.published_at,
    s.published_kb_version_id,
    kb.version_label        AS published_kb_label
FROM knowledge_snapshot s
JOIN knowledge_source ks           ON ks.id = s.source_id
LEFT JOIN knowledge_base_version kb ON kb.id = s.published_kb_version_id
WHERE s.publish_status = 'PUBLISHED';

-- ----------------------------------------------------------------------------
-- 合同版本概览：块数量、确认状态、最近导出校验
-- ----------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_contract_version_summary AS
SELECT
    cv.id                   AS contract_version_id,
    cv.contract_id,
    c.title                 AS contract_title,
    cv.version_no,
    cv.source_kind,
    cv.source_format,
    cv.text_sha256,
    cv.text_char_count,
    cv.created_at,
    (c.current_version_id = cv.id) AS is_current,
    (SELECT COUNT(*) FROM contract_block b
      WHERE b.contract_version_id = cv.id) AS block_count,
    (SELECT COUNT(*) FROM contract_version_confirmation cc
      WHERE cc.contract_version_id = cv.id
        AND cc.confirmation_type = 'CONTENT') AS content_confirmed,
    (SELECT COUNT(*) FROM contract_version_confirmation cc2
      WHERE cc2.contract_version_id = cv.id
        AND cc2.confirmation_type = 'PARTY') AS party_confirmed,
    (SELECT ce.verification_status
       FROM contract_export ce
      WHERE ce.contract_version_id = cv.id
      ORDER BY ce.exported_at DESC
      LIMIT 1)              AS latest_export_status
FROM contract_version cv
JOIN contract c ON c.id = cv.contract_id;

-- ----------------------------------------------------------------------------
-- 审查发现与证据/参考引用数量：用于检查证据链完整性
-- ----------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_review_finding_audit AS
SELECT
    r.id                    AS run_id,
    rf.id                   AS finding_id,
    rf.rule_id,
    rf.status,
    rf.explanation,
    (SELECT COUNT(*) FROM review_finding_citation rfc
      WHERE rfc.finding_id = rf.id
        AND rfc.citation_role = 'EVIDENCE') AS evidence_count,
    (SELECT COUNT(*) FROM review_finding_citation rfc2
      WHERE rfc2.finding_id = rf.id
        AND rfc2.citation_role = 'REFERENCE') AS reference_count
FROM review_finding rf
JOIN review_result rr ON rr.id = rf.review_result_id
JOIN agent_run r      ON r.id = rr.run_id;
