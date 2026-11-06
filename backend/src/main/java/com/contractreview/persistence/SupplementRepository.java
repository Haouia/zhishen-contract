package com.contractreview.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;

/**
 * 问答补查尝试 Repository（JdbcClient 手写 SQL）。
 *
 * <p>负责表：{@code supplement_attempt}。阶段⑤ T5.2：法律 MCP 补查每次写一条尝试
 * （stage=LEGAL_MCP、attempt_no 自增、真实状态 STARTED→SUCCEEDED/FAILED），失败如实留档；
 * 补查链（本地→MCP→官方网页顺序、计数预算）在阶段⑤ T5.3 闭环。</p>
 */
@Repository
public class SupplementRepository {

    private final JdbcClient db;

    public SupplementRepository(JdbcClient db) {
        this.db = db;
    }

    /** 取 (run_id, stage) 的下一个 attempt_no（≥1）。 */
    public int nextAttemptNo(String runId, String stage) {
        Integer max = db.sql("""
                SELECT COALESCE(MAX(attempt_no), 0) FROM supplement_attempt
                 WHERE run_id = :runId AND stage = :stage
                """)
                .param("runId", runId)
                .param("stage", stage)
                .query(Integer.class)
                .single();
        return (max == null ? 0 : max) + 1;
    }

    /** 插入 STARTED 尝试，返回 id。 */
    public String insertStarted(String id, String runId, String stage, int attemptNo,
            int searchCount, int fetchCount) {
        db.sql("""
                INSERT INTO supplement_attempt
                    (id, run_id, stage, attempt_no, status, search_count, fetch_count)
                VALUES (:id, :runId, :stage, :attemptNo, 'STARTED', :searchCount, :fetchCount)
                """)
                .param("id", id)
                .param("runId", runId)
                .param("stage", stage)
                .param("attemptNo", attemptNo)
                .param("searchCount", searchCount)
                .param("fetchCount", fetchCount)
                .update();
        return id;
    }

    /** 结算尝试（SUCCEEDED/FAILED），写摘要/错误与 finished_at。 */
    public int finish(String id, String status, String resultSummary, String errorMessage) {
        return db.sql("""
                UPDATE supplement_attempt
                   SET status = :status,
                       result_summary = :resultSummary,
                       error_message = :errorMessage,
                       finished_at = CURRENT_TIMESTAMP(3)
                 WHERE id = :id AND status = 'STARTED'
                """)
                .param("id", id)
                .param("status", status)
                .param("resultSummary", resultSummary, Types.VARCHAR)
                .param("errorMessage", errorMessage, Types.VARCHAR)
                .update();
    }
}
