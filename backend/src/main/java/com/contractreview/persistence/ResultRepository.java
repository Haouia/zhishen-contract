package com.contractreview.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.util.List;
import java.util.Optional;

/**
 * 结果聚合 Repository（JdbcClient 手写 SQL）。
 *
 * <p>负责表：{@code review_result}、{@code review_finding}、{@code citation}、
 * {@code review_finding_citation}、{@code review_revision}、{@code run_block_coverage}、
 * {@code question_result}、{@code question_citation}。</p>
 *
 * <p>不变量（§7.1）：审查结果每项规则至多一条、总计 ≤5（DB 唯一/CHECK）；RISK/NO_ISSUE
 * 有合同证据、MISSING 无证据；ANSWERED 必须 ≥1 引用且 PASSED。落库复验在
 * {@code ToolGatewayService.submitReview} 完成，本类只做写库与查询。</p>
 */
@Repository
public class ResultRepository {

    private final JdbcClient db;

    public ResultRepository(JdbcClient db) {
        this.db = db;
    }

    // ── 审查结果（review_result + finding + citation + revision） ──

    /** 修改候选（人工决定与冲突矩阵数据源）。 */
    public record Revision(String id, String candidateId, String ruleId, String operation,
            String anchorBlockId, String originalText, String replacementText, String reason,
            String sourceTextSha256, String status) {}

    /** 审查结果头（查询用）。 */
    public record ReviewResult(String id, String runId, String contractVersionId,
            String ruleVersionId, String validationStatus, boolean fullTextCovered,
            int coverageBlockCount, int totalBlockCount, String reportJson) {}

    public void updateReviewReport(String resultId, String reportJson) {
        db.sql("UPDATE review_result SET report_json = :reportJson WHERE id = :resultId")
                .param("reportJson", reportJson).param("resultId", resultId).update();
    }

    /** 插入审查结果头。 */
    public int insertReviewResult(String id, String runId, String contractVersionId,
            String ruleVersionId, String validationStatus, String validationDetailsJson,
            boolean fullTextCovered, int coverageBlockCount, int totalBlockCount,
            String reportJson) {
        return db.sql("""
                INSERT INTO review_result
                    (id, run_id, contract_version_id, review_rule_version_id, validation_status,
                     validation_details, full_text_covered, coverage_block_count, total_block_count,
                     report_json, validated_at)
                VALUES (:id, :runId, :contractVersionId, :ruleVersionId, :validationStatus,
                     :validationDetails, :fullTextCovered, :coverageBlockCount, :totalBlockCount,
                     :reportJson, CURRENT_TIMESTAMP(3))
                """)
                .param("id", id)
                .param("runId", runId)
                .param("contractVersionId", contractVersionId)
                .param("ruleVersionId", ruleVersionId)
                .param("validationStatus", validationStatus)
                .param("validationDetails", validationDetailsJson, Types.VARCHAR)
                .param("fullTextCovered", fullTextCovered)
                .param("coverageBlockCount", coverageBlockCount)
                .param("totalBlockCount", totalBlockCount)
                .param("reportJson", reportJson)
                .update();
    }

    /** 插入审查发现，返回自增 id。 */
    public long insertFinding(String reviewResultId, String ruleId, String status,
            String explanation, int seqNo) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO review_finding (review_result_id, rule_id, status, explanation, seq_no)
                VALUES (:reviewResultId, :ruleId, :status, :explanation, :seqNo)
                """)
                .param("reviewResultId", reviewResultId)
                .param("ruleId", ruleId)
                .param("status", status)
                .param("explanation", explanation)
                .param("seqNo", seqNo)
                .update(keyHolder, "id");
        return keyHolder.getKey().longValue();
    }

    /** 插入统一引用（citation），返回自增 id。 */
    public long insertCitation(String sourceType, String sourceRef, String sourceVersionId,
            String sourceVersionLabel, String quoteText, String quoteSha256, String locatorJson,
            String validationStatus, String validationNote) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO citation
                    (source_type, source_ref, source_version_id, source_version_label,
                     quote_text, quote_sha256, locator_json, validation_status, validation_note)
                VALUES (:sourceType, :sourceRef, :sourceVersionId, :sourceVersionLabel,
                     :quoteText, :quoteSha256, :locatorJson, :validationStatus, :validationNote)
                """)
                .param("sourceType", sourceType)
                .param("sourceRef", sourceRef)
                .param("sourceVersionId", sourceVersionId, Types.VARCHAR)
                .param("sourceVersionLabel", sourceVersionLabel, Types.VARCHAR)
                .param("quoteText", quoteText)
                .param("quoteSha256", quoteSha256)
                .param("locatorJson", locatorJson)
                .param("validationStatus", validationStatus)
                .param("validationNote", validationNote, Types.VARCHAR)
                .update(keyHolder, "id");
        return keyHolder.getKey().longValue();
    }

    /** 关联发现与引用（EVIDENCE / REFERENCE）。 */
    public int insertFindingCitation(long findingId, long citationId, String role, int seqNo) {
        return db.sql("""
                INSERT INTO review_finding_citation (finding_id, citation_id, citation_role, seq_no)
                VALUES (:findingId, :citationId, :role, :seqNo)
                """)
                .param("findingId", findingId)
                .param("citationId", citationId)
                .param("role", role)
                .param("seqNo", seqNo)
                .update();
    }

    /** 插入修改候选（id 为 DB 主键 UUID，candidateId 为 Python 候选 id）。 */
    public int insertRevision(String id, String candidateId, String reviewResultId, String ruleId,
            String operation, String targetVersionId, String anchorBlockId, String originalText,
            String replacementText, String reason, String sourceTextSha256) {
        return db.sql("""
                INSERT INTO review_revision
                    (id, candidate_id, review_result_id, rule_id, operation,
                     target_contract_version_id, anchor_block_id, original_text, replacement_text,
                     reason, source_text_sha256)
                VALUES (:id, :candidateId, :reviewResultId, :ruleId, :operation,
                     :targetVersionId, :anchorBlockId, :originalText, :replacementText,
                     :reason, :sourceTextSha256)
                """)
                .param("id", id)
                .param("candidateId", candidateId)
                .param("reviewResultId", reviewResultId)
                .param("ruleId", ruleId)
                .param("operation", operation)
                .param("targetVersionId", targetVersionId)
                .param("anchorBlockId", anchorBlockId)
                .param("originalText", originalText)
                .param("replacementText", replacementText)
                .param("reason", reason)
                .param("sourceTextSha256", sourceTextSha256)
                .update();
    }

    /** 按运行查全部修改候选（PROPOSED 状态，人工决定数据源）。 */
    public List<Revision> findRevisionsByRunId(String runId) {
        return db.sql("""
                SELECT r.id, r.candidate_id, r.rule_id, r.operation, r.anchor_block_id,
                       r.original_text, r.replacement_text, r.reason, r.source_text_sha256, r.status
                  FROM review_revision r
                  JOIN review_result rr ON rr.id = r.review_result_id
                 WHERE rr.run_id = :runId
                 ORDER BY r.created_at
                """)
                .param("runId", runId)
                .query((rs, i) -> new Revision(
                        rs.getString("id"),
                        rs.getString("candidate_id"),
                        rs.getString("rule_id"),
                        rs.getString("operation"),
                        rs.getString("anchor_block_id"),
                        rs.getString("original_text"),
                        rs.getString("replacement_text"),
                        rs.getString("reason"),
                        rs.getString("source_text_sha256"),
                        rs.getString("status")))
                .list();
    }

    /** 按运行查审查结果头。 */
    public Optional<ReviewResult> findReviewResultByRunId(String runId) {
        return db.sql("""
                SELECT id, run_id, contract_version_id, review_rule_version_id, validation_status,
                       full_text_covered, coverage_block_count, total_block_count, report_json
                  FROM review_result
                 WHERE run_id = :runId
                """)
                .param("runId", runId)
                .query((rs, i) -> new ReviewResult(
                        rs.getString("id"),
                        rs.getString("run_id"),
                        rs.getString("contract_version_id"),
                        rs.getString("review_rule_version_id"),
                        rs.getString("validation_status"),
                        rs.getBoolean("full_text_covered"),
                        rs.getInt("coverage_block_count"),
                        rs.getInt("total_block_count"),
                        rs.getString("report_json")))
                .optional();
    }

    /** 标记修改候选失效（原文/摘要变化）。 */
    public int invalidateRevision(String revisionId, String reason) {
        return db.sql("""
                UPDATE review_revision
                   SET status = 'INVALIDATED', invalidated_at = CURRENT_TIMESTAMP(3),
                       invalidated_reason = :reason
                 WHERE id = :revisionId AND status = 'PROPOSED'
                """)
                .param("revisionId", revisionId)
                .param("reason", reason)
                .update();
    }

    // ── 覆盖（run_block_coverage） ──

    /** upsert 块覆盖：首次读序号取小、最近读取大、计数累加。 */
    public int upsertRunBlockCoverage(String runId, String contractVersionId, String blockId,
            int readSeq) {
        return db.sql("""
                INSERT INTO run_block_coverage
                    (run_id, contract_version_id, block_id, first_read_seq, last_read_seq, read_count)
                VALUES (:runId, :contractVersionId, :blockId, :readSeq, :readSeq, 1)
                ON DUPLICATE KEY UPDATE
                    first_read_seq = LEAST(first_read_seq, :readSeq),
                    last_read_seq = GREATEST(last_read_seq, :readSeq),
                    read_count = read_count + 1
                """)
                .param("runId", runId)
                .param("contractVersionId", contractVersionId)
                .param("blockId", blockId)
                .param("readSeq", readSeq)
                .update();
    }

    /** 查运行已读块 id 集合（覆盖校验的 seen 来源）。 */
    public List<String> findCoveredBlockIds(String runId) {
        return db.sql("""
                SELECT block_id FROM run_block_coverage WHERE run_id = :runId ORDER BY block_id
                """)
                .param("runId", runId)
                .query(String.class)
                .list();
    }

    // ── 问答结果（question_result + question_citation） ──

    /** 插入问答业务结果。 */
    public int insertQuestionResult(String id, String runId, String businessStatus,
            String answerText, String insufficientReason, String neededInfo, String failureReason,
            String retrievalScopeJson, String supplementStatus, String supplementNote,
            String validationStatus, String validationDetailsJson) {
        return db.sql("""
                INSERT INTO question_result
                    (id, run_id, business_status, answer_text, insufficient_reason, needed_info,
                     failure_reason, retrieval_scope_json, supplement_status, supplement_note,
                     validation_status, validation_details, validated_at)
                VALUES (:id, :runId, :businessStatus, :answerText, :insufficientReason, :neededInfo,
                     :failureReason, :retrievalScopeJson, :supplementStatus, :supplementNote,
                     :validationStatus, :validationDetails, CURRENT_TIMESTAMP(3))
                """)
                .param("id", id)
                .param("runId", runId)
                .param("businessStatus", businessStatus)
                .param("answerText", answerText, Types.VARCHAR)
                .param("insufficientReason", insufficientReason, Types.VARCHAR)
                .param("neededInfo", neededInfo, Types.VARCHAR)
                .param("failureReason", failureReason, Types.VARCHAR)
                .param("retrievalScopeJson", retrievalScopeJson)
                .param("supplementStatus", supplementStatus)
                .param("supplementNote", supplementNote, Types.VARCHAR)
                .param("validationStatus", validationStatus)
                .param("validationDetails", validationDetailsJson, Types.VARCHAR)
                .update();
    }

    /** 关联问答结果与引用。 */
    public int insertQuestionCitation(String questionResultId, long citationId, int seqNo,
            String usageType) {
        return db.sql("""
                INSERT INTO question_citation (question_result_id, citation_id, seq_no, usage_type)
                VALUES (:questionResultId, :citationId, :seqNo, :usageType)
                """)
                .param("questionResultId", questionResultId)
                .param("citationId", citationId)
                .param("seqNo", seqNo)
                .param("usageType", usageType)
                .update();
    }

    /** 问答结果头（查询用）。 */
    public record QuestionResult(String id, String runId, String businessStatus, String answerText,
            String insufficientReason, String neededInfo, String failureReason,
            String retrievalScopeJson, String supplementStatus, String supplementNote,
            String validationStatus, String validationDetailsJson) {}

    /** 按运行查问答结果头。 */
    public Optional<QuestionResult> findQuestionResultByRunId(String runId) {
        return db.sql("""
                SELECT id, run_id, business_status, answer_text, insufficient_reason, needed_info,
                       failure_reason, retrieval_scope_json, supplement_status, supplement_note,
                       validation_status, validation_details
                  FROM question_result
                 WHERE run_id = :runId
                """)
                .param("runId", runId)
                .query((rs, i) -> new QuestionResult(
                        rs.getString("id"),
                        rs.getString("run_id"),
                        rs.getString("business_status"),
                        rs.getString("answer_text"),
                        rs.getString("insufficient_reason"),
                        rs.getString("needed_info"),
                        rs.getString("failure_reason"),
                        rs.getString("retrieval_scope_json"),
                        rs.getString("supplement_status"),
                        rs.getString("supplement_note"),
                        rs.getString("validation_status"),
                        rs.getString("validation_details")))
                .optional();
    }

    /** 问答引用（join question_citation + citation，按 seq_no 升序）。 */
    public record QuestionCitation(String sourceType, String sourceRef, String sourceVersionId,
            String sourceVersionLabel, String quoteText, int seqNo, String usageType) {}

    /** 按运行查问答引用。 */
    public List<QuestionCitation> findQuestionCitationsByRunId(String runId) {
        return db.sql("""
                SELECT c.source_type, c.source_ref, c.source_version_id, c.source_version_label,
                       c.quote_text, qc.seq_no, qc.usage_type
                  FROM question_citation qc
                  JOIN question_result qr ON qr.id = qc.question_result_id
                  JOIN citation c ON c.id = qc.citation_id
                 WHERE qr.run_id = :runId
                 ORDER BY qc.seq_no
                """)
                .param("runId", runId)
                .query((rs, i) -> new QuestionCitation(
                        rs.getString("source_type"),
                        rs.getString("source_ref"),
                        rs.getString("source_version_id"),
                        rs.getString("source_version_label"),
                        rs.getString("quote_text"),
                        rs.getInt("seq_no"),
                        rs.getString("usage_type")))
                .list();
    }
}
