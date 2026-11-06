package com.contractreview.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 修改决定聚合 Repository（JdbcClient 手写 SQL）。
 *
 * <p>负责表：{@code review_decision}、{@code revision_decision_item}。</p>
 *
 * <p>不变量（§6.7/§7.1）：结果版本必须是运行合同版本的直接子版本；
 * no_content_change=1 时接受数为 0 且结果版本为空；接受数>0 必须产生直接子版本；
 * decision_item 接受/拒绝数须与 review_decision 计数一致（DB 触发器 trg_rd_match_run 兜底）。</p>
 */
@Repository
public class DecisionRepository {

    private final JdbcClient db;

    public DecisionRepository(JdbcClient db) {
        this.db = db;
    }

    /** 修改决定头（查询用）。 */
    public record Decision(String id, String runId, String requestSha256, int acceptedCount,
            int rejectedCount, String resultVersionId, boolean noContentChange,
            String decidedBy, LocalDateTime decidedAt) {}

    /** 逐条决定明细。 */
    public record DecisionItem(String decisionId, String revisionId, String decision, String note) {}

    /** 插入修改决定头。 */
    public int insertReviewDecision(String id, String runId, String requestSha256,
            int acceptedCount, int rejectedCount, String resultVersionId, boolean noContentChange,
            String decidedBy) {
        return db.sql("""
                INSERT INTO review_decision
                    (id, run_id, request_sha256, accepted_count, rejected_count,
                     result_contract_version_id, no_content_change, decided_by)
                VALUES (:id, :runId, :requestSha256, :acceptedCount, :rejectedCount,
                     :resultVersionId, :noContentChange, :decidedBy)
                """)
                .param("id", id)
                .param("runId", runId)
                .param("requestSha256", requestSha256)
                .param("acceptedCount", acceptedCount)
                .param("rejectedCount", rejectedCount)
                .param("resultVersionId", resultVersionId, Types.VARCHAR)
                .param("noContentChange", noContentChange)
                .param("decidedBy", decidedBy)
                .update();
    }

    /** 插入逐条决定明细。 */
    public int insertDecisionItem(String decisionId, String revisionId, String decision,
            String note) {
        return db.sql("""
                INSERT INTO revision_decision_item (decision_id, revision_id, decision, note)
                VALUES (:decisionId, :revisionId, :decision, :note)
                """)
                .param("decisionId", decisionId)
                .param("revisionId", revisionId)
                .param("decision", decision)
                .param("note", note, Types.VARCHAR)
                .update();
    }

    /** 按运行查修改决定（幂等复用）。 */
    public Optional<Decision> findDecisionByRunId(String runId) {
        return db.sql("""
                SELECT id, run_id, request_sha256, accepted_count, rejected_count,
                       result_contract_version_id, no_content_change, decided_by, decided_at
                  FROM review_decision
                 WHERE run_id = :runId
                """)
                .param("runId", runId)
                .query((rs, i) -> new Decision(
                        rs.getString("id"),
                        rs.getString("run_id"),
                        rs.getString("request_sha256"),
                        rs.getInt("accepted_count"),
                        rs.getInt("rejected_count"),
                        rs.getString("result_contract_version_id"),
                        rs.getBoolean("no_content_change"),
                        rs.getString("decided_by"),
                        rs.getObject("decided_at", LocalDateTime.class)))
                .optional();
    }

    /** 按决定查逐条明细。 */
    public List<DecisionItem> findItemsByDecisionId(String decisionId) {
        return db.sql("""
                SELECT decision_id, revision_id, decision, note
                  FROM revision_decision_item
                 WHERE decision_id = :decisionId
                """)
                .param("decisionId", decisionId)
                .query((rs, i) -> new DecisionItem(
                        rs.getString("decision_id"),
                        rs.getString("revision_id"),
                        rs.getString("decision"),
                        rs.getString("note")))
                .list();
    }
}
