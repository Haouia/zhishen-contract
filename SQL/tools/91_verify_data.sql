-- ============================================================================
-- 智审合同 MySQL 数据一致性检查
--
-- 用法：
--   mysql -u root -p contract_review < tools/91_verify_data.sql
--
-- 输出说明：
--   每条检查的 violations 必须为 0；最后的 overall 必须为 PASS。
--   本脚本只读，不修改业务数据。
--
-- 说明：
--   数据库约束已经覆盖唯一有效版本、计数上限、版本固定、快照不可变等规则；
--   本脚本补充检查跨表引用、全文片段可定位、发布状态与内容摘要等一致性。
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+00:00';

DROP TEMPORARY TABLE IF EXISTS _verify_results;
CREATE TEMPORARY TABLE _verify_results AS
SELECT 'rule_active_version_count_not_one' AS check_name,
       CASE WHEN (SELECT COUNT(*) FROM review_rule_version WHERE status = 'ACTIVE') = 1 THEN 0 ELSE 1 END AS violations
UNION ALL
SELECT 'rule_versions_with_wrong_rule_count',
       COUNT(*) FROM (
           SELECT rv.id
             FROM review_rule_version rv
             LEFT JOIN review_rule r ON r.rule_version_id = rv.id
            GROUP BY rv.id
           HAVING COUNT(r.id) <> 5
       ) x
UNION ALL
SELECT 'kb_active_version_count_not_one',
       CASE WHEN (SELECT COUNT(*) FROM knowledge_base_version WHERE status = 'ACTIVE') = 1 THEN 0 ELSE 1 END
UNION ALL
SELECT 'active_kb_snapshot_count_mismatch',
       COUNT(*) FROM knowledge_base_version kb
        WHERE kb.status = 'ACTIVE'
          AND kb.snapshot_count <> (SELECT COUNT(*) FROM knowledge_base_version_item i
                                      WHERE i.kb_version_id = kb.id)
UNION ALL
SELECT 'active_kb_chunk_count_mismatch',
       COUNT(*) FROM knowledge_base_version kb
        WHERE kb.status = 'ACTIVE'
          AND kb.chunk_count <> (
              SELECT COUNT(*) FROM knowledge_chunk kc
                JOIN knowledge_base_version_item i ON i.snapshot_id = kc.snapshot_id
               WHERE i.kb_version_id = kb.id)
UNION ALL
SELECT 'contract_current_version_mismatch',
       COUNT(*) FROM contract c
       LEFT JOIN contract_version cv ON cv.id = c.current_version_id
        WHERE c.current_version_id IS NOT NULL
          AND (cv.id IS NULL OR cv.contract_id <> c.id)
UNION ALL
SELECT 'contract_version_without_blocks',
       COUNT(*) FROM contract_version cv
        WHERE NOT EXISTS (SELECT 1 FROM contract_block b WHERE b.contract_version_id = cv.id)
UNION ALL
SELECT 'root_contract_version_without_source',
       COUNT(*) FROM contract_version cv
        WHERE cv.parent_version_id IS NULL
          AND NOT EXISTS (SELECT 1 FROM contract_version_source s WHERE s.contract_version_id = cv.id)
UNION ALL
SELECT 'generated_version_without_decision',
       COUNT(*) FROM contract_version
        WHERE parent_version_id IS NOT NULL AND created_by_decision_id IS NULL
UNION ALL
SELECT 'contract_version_text_digest_mismatch',
       COUNT(*) FROM contract_version
        WHERE text_sha256 <> SHA2(extracted_text, 256)
UNION ALL
SELECT 'pasted_source_digest_mismatch',
       COUNT(*) FROM contract_version_source
        WHERE source_kind = 'PASTED_TEXT'
          AND (raw_text_sha256 IS NULL OR raw_text_snapshot IS NULL
               OR raw_text_sha256 <> SHA2(raw_text_snapshot, 256))
UNION ALL
SELECT 'review_results_with_wrong_finding_count',
       COUNT(*) FROM review_result rr
        WHERE (SELECT COUNT(*) FROM review_finding rf WHERE rf.review_result_id = rr.id) <> 5
UNION ALL
SELECT 'review_result_version_mismatch',
       COUNT(*) FROM review_result rr
        JOIN agent_run r ON r.id = rr.run_id
        WHERE r.run_type <> 'REVIEW'
           OR NOT (rr.contract_version_id <=> r.contract_version_id)
           OR NOT (rr.review_rule_version_id <=> r.review_rule_version_id)
UNION ALL
SELECT 'risk_or_no_issue_without_evidence',
       COUNT(*) FROM review_finding rf
        WHERE rf.status IN ('RISK','NO_ISSUE')
          AND NOT EXISTS (SELECT 1 FROM review_finding_citation rfc
                           WHERE rfc.finding_id = rf.id AND rfc.citation_role = 'EVIDENCE')
UNION ALL
SELECT 'missing_with_evidence',
       COUNT(*) FROM review_finding rf
        WHERE rf.status = 'MISSING'
          AND EXISTS (SELECT 1 FROM review_finding_citation rfc
                       WHERE rfc.finding_id = rf.id AND rfc.citation_role = 'EVIDENCE')
UNION ALL
SELECT 'evidence_citation_not_contract',
       COUNT(*) FROM review_finding_citation rfc
        JOIN citation c ON c.id = rfc.citation_id
        WHERE rfc.citation_role = 'EVIDENCE' AND c.source_type <> 'CONTRACT_BLOCK'
UNION ALL
SELECT 'revision_anchor_text_mismatch',
       COUNT(*) FROM review_revision rv
       LEFT JOIN contract_block b ON b.contract_version_id = rv.target_contract_version_id
                                 AND b.block_id = rv.anchor_block_id
       LEFT JOIN contract_version cv ON cv.id = rv.target_contract_version_id
        WHERE b.id IS NULL
           OR rv.original_text <> b.text
           OR rv.source_text_sha256 <> cv.text_sha256
UNION ALL
SELECT 'decision_counts_mismatch',
       COUNT(*) FROM review_decision d
        WHERE d.accepted_count <> (
                  SELECT COUNT(*) FROM revision_decision_item i
                   WHERE i.decision_id = d.id AND i.decision = 'ACCEPTED')
           OR d.rejected_count <> (
                  SELECT COUNT(*) FROM revision_decision_item i
                   WHERE i.decision_id = d.id AND i.decision = 'REJECTED')
UNION ALL
SELECT 'decision_result_version_not_child',
       COUNT(*) FROM review_decision d
        JOIN agent_run r ON r.id = d.run_id
        LEFT JOIN contract_version dst ON dst.id = d.result_contract_version_id
        WHERE d.result_contract_version_id IS NOT NULL
          AND (dst.id IS NULL OR NOT (dst.parent_version_id <=> r.contract_version_id))
UNION ALL
SELECT 'answered_without_citation',
       COUNT(*) FROM question_result qr
        WHERE qr.business_status = 'ANSWERED'
          AND NOT EXISTS (SELECT 1 FROM question_citation qc WHERE qc.question_result_id = qr.id)
UNION ALL
SELECT 'answered_not_validated',
       COUNT(*) FROM question_result
        WHERE business_status = 'ANSWERED' AND validation_status <> 'PASSED'
UNION ALL
SELECT 'question_task_run_type_mismatch',
       COUNT(*) FROM question_task qt
        JOIN agent_run r ON r.id = qt.run_id
        WHERE r.run_type <> 'QUESTION'
UNION ALL
SELECT 'review_task_run_type_mismatch',
       COUNT(*) FROM review_task rt
        JOIN agent_run r ON r.id = rt.run_id
        WHERE r.run_type <> 'REVIEW'
UNION ALL
SELECT 'contract_citation_block_missing',
       COUNT(*) FROM citation c
       LEFT JOIN contract_block b ON b.contract_version_id = c.source_version_id
                                 AND b.block_id = c.source_ref
        WHERE c.source_type = 'CONTRACT_BLOCK' AND b.id IS NULL
UNION ALL
SELECT 'contract_citation_quote_not_found',
       COUNT(*) FROM citation c
        JOIN contract_block b ON b.contract_version_id = c.source_version_id
                             AND b.block_id = c.source_ref
        WHERE c.source_type = 'CONTRACT_BLOCK'
          AND LOCATE(c.quote_text, b.text) = 0
UNION ALL
SELECT 'knowledge_citation_chunk_missing',
       COUNT(*) FROM citation c
       LEFT JOIN knowledge_chunk kc ON kc.snapshot_id = c.source_version_id
                                   AND kc.chunk_id = c.source_ref
        WHERE c.source_type = 'KNOWLEDGE_CHUNK' AND kc.id IS NULL
UNION ALL
SELECT 'knowledge_citation_quote_not_found',
       COUNT(*) FROM citation c
        JOIN knowledge_chunk kc ON kc.snapshot_id = c.source_version_id
                               AND kc.chunk_id = c.source_ref
        WHERE c.source_type = 'KNOWLEDGE_CHUNK'
          AND LOCATE(c.quote_text, kc.text) = 0
UNION ALL
SELECT 'citation_quote_digest_mismatch',
       COUNT(*) FROM citation
        WHERE quote_sha256 <> SHA2(quote_text, 256)
UNION ALL
SELECT 'snapshot_content_digest_mismatch',
       COUNT(*) FROM knowledge_snapshot
        WHERE content_sha256 <> SHA2(content, 256)
UNION ALL
SELECT 'chunk_content_digest_mismatch',
       COUNT(*) FROM knowledge_chunk
        WHERE content_sha256 <> SHA2(text, 256)
UNION ALL
SELECT 'kb_item_hash_mismatch',
       COUNT(*) FROM knowledge_base_version_item i
        JOIN knowledge_snapshot s ON s.id = i.snapshot_id
        WHERE i.snapshot_content_sha256 <> s.content_sha256
UNION ALL
SELECT 'kb_item_not_published',
       COUNT(*) FROM knowledge_base_version_item i
        JOIN knowledge_snapshot s ON s.id = i.snapshot_id
        WHERE s.publish_status <> 'PUBLISHED'
UNION ALL
SELECT 'snapshot_review_hash_mismatch',
       COUNT(*) FROM knowledge_snapshot_review r
        JOIN knowledge_snapshot s ON s.id = r.snapshot_id
        WHERE r.snapshot_content_sha256 <> s.content_sha256
UNION ALL
SELECT 'unknown_cost_with_value_external',
       COUNT(*) FROM external_call
        WHERE cost_known = 0 AND cost_estimate_micro IS NOT NULL
UNION ALL
SELECT 'unknown_cost_with_value_run',
       COUNT(*) FROM agent_run
        WHERE cost_known = 0 AND cost_estimate_micro IS NOT NULL
UNION ALL
SELECT 'legal_reference_content_digest_mismatch',
       COUNT(*) FROM legal_reference
        WHERE content IS NOT NULL
          AND (content_sha256 IS NULL OR content_sha256 <> SHA2(content, 256))
UNION ALL
SELECT 'export_passed_hash_mismatch',
       COUNT(*) FROM contract_export
        WHERE verification_status = 'PASSED'
          AND verified_text_sha256 <> expected_text_sha256;

SELECT check_name, violations FROM _verify_results ORDER BY check_name;

SELECT CASE WHEN SUM(violations) = 0 THEN 'PASS' ELSE 'FAIL' END AS overall,
       COALESCE(SUM(violations), 0) AS total_violations
  FROM _verify_results;

DROP TEMPORARY TABLE _verify_results;
