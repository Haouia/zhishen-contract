package com.contractreview.persistence;

import com.contractreview.agent.RunLimits;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.util.List;
import java.util.Optional;

/**
 * 外部调用聚合 Repository（JdbcClient 手写 SQL）。
 *
 * <p>负责表：{@code external_call}、{@code manual_call_review}。</p>
 *
 * <p>不变量（§6.6/§7.1）：{@code (run_id, step_no)} 唯一；DONE 必须有响应摘要；
 * SENDING/UNCERTAIN 禁止自动重发；manual_call_review.conclusion 仅
 * CONFIRMED_DONE / CONFIRMED_NOT_SENT / INCONCLUSIVE。</p>
 */
@Repository
public class ExternalCallRepository {

    /** 一条外部调用记录（供 claim 去重/复用/状态流转）。 */
    public record ExternalCall(
            long id, String runId, int stepNo, String callKind, String provider, String toolName,
            String requestSha256, String sendState, String responsePayload, String responseSha256,
            Long reusedFromCallId, String usageJson, Integer latencyMs,
            Long costMicro, String costCurrency, boolean costKnown,
            String errorCode, String errorMessage) {}

    private final JdbcClient db;

    public ExternalCallRepository(JdbcClient db) {
        this.db = db;
    }

    /** 按唯一键 (run_id, step_no) 查调用。 */
    public Optional<ExternalCall> findByRunAndStep(String runId, int stepNo) {
        return db.sql("""
                SELECT id, run_id, step_no, call_kind, provider, tool_name,
                       request_sha256, send_state, response_payload, response_sha256,
                       reused_from_call_id, usage_json, latency_ms,
                       cost_estimate_micro, cost_currency, cost_known, error_code, error_message
                  FROM external_call
                 WHERE run_id = :runId AND step_no = :stepNo
                """)
                .param("runId", runId)
                .param("stepNo", stepNo)
                .query((rs, i) -> new ExternalCall(
                        rs.getLong("id"),
                        rs.getString("run_id"),
                        rs.getInt("step_no"),
                        rs.getString("call_kind"),
                        rs.getString("provider"),
                        rs.getString("tool_name"),
                        rs.getString("request_sha256"),
                        rs.getString("send_state"),
                        rs.getString("response_payload"),
                        rs.getString("response_sha256"),
                        nullableLong(rs.getObject("reused_from_call_id")),
                        rs.getString("usage_json"),
                        nullableInt(rs.getObject("latency_ms")),
                        nullableLong(rs.getObject("cost_estimate_micro")),
                        rs.getString("cost_currency"),
                        rs.getBoolean("cost_known"),
                        rs.getString("error_code"),
                        rs.getString("error_message")))
                .optional();
    }

    /** 按主键 id 查调用（人工核对定位 external_call）。 */
    public Optional<ExternalCall> findById(long id) {
        return db.sql("""
                SELECT id, run_id, step_no, call_kind, provider, tool_name,
                       request_sha256, send_state, response_payload, response_sha256,
                       reused_from_call_id, usage_json, latency_ms,
                       cost_estimate_micro, cost_currency, cost_known, error_code, error_message
                  FROM external_call
                 WHERE id = :id
                """)
                .param("id", id)
                .query((rs, i) -> new ExternalCall(
                        rs.getLong("id"),
                        rs.getString("run_id"),
                        rs.getInt("step_no"),
                        rs.getString("call_kind"),
                        rs.getString("provider"),
                        rs.getString("tool_name"),
                        rs.getString("request_sha256"),
                        rs.getString("send_state"),
                        rs.getString("response_payload"),
                        rs.getString("response_sha256"),
                        nullableLong(rs.getObject("reused_from_call_id")),
                        rs.getString("usage_json"),
                        nullableInt(rs.getObject("latency_ms")),
                        nullableLong(rs.getObject("cost_estimate_micro")),
                        rs.getString("cost_currency"),
                        rs.getBoolean("cost_known"),
                        rs.getString("error_code"),
                        rs.getString("error_message")))
                .optional();
    }

    /** 在同一次审查内复用相同议题的供应商报文。 */
    public Optional<ExternalCall> findLegalSearch(String runId, String requestSha256) {
        return db.sql("""
                SELECT step_no FROM external_call
                 WHERE run_id = :runId AND call_kind = 'LEGAL_MCP'
                   AND tool_name = 'search_law_articles' AND request_sha256 = :requestSha256
                 ORDER BY step_no DESC LIMIT 1
                """)
                .param("runId", runId).param("requestSha256", requestSha256)
                .query(Integer.class).optional()
                .flatMap(step -> findByRunAndStep(runId, step));
    }

    /** 插入 RESERVED 记录，返回自增 id。 */
    public long insertReserved(String runId, int stepNo, String callKind, String provider,
            String requestSha256, String requestSummaryJson) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO external_call
                    (run_id, step_no, call_kind, provider, request_sha256, request_summary, send_state)
                VALUES (:runId, :stepNo, :callKind, :provider, :requestSha256, :requestSummary, 'RESERVED')
                """)
                .param("runId", runId)
                .param("stepNo", stepNo)
                .param("callKind", callKind)
                .param("provider", provider)
                .param("requestSha256", requestSha256)
                .param("requestSummary", requestSummaryJson, Types.VARCHAR)
                .update(keyHolder, "id");
        return keyHolder.getKey().longValue();
    }

    /**
     * 取 run 内下一个 step_no（各 call_kind 共用同一序列：模型轮次 1..8，补查从 9+ 起）。
     *
     * <p>先锁定 {@code agent_run} 父行再 MAX+1，把同一 run 的 step 分配串行化；调用方必须
     * 处于事务内（当前调用点均在 {@code TransactionTemplate} 中），否则锁会随语句立即释放。</p>
     */
    public int nextStepNo(String runId) {
        db.sql("SELECT id FROM agent_run WHERE id = :runId FOR UPDATE")
                .param("runId", runId)
                .query(String.class)
                .optional();
        Integer max = db.sql("SELECT COALESCE(MAX(step_no), 0) FROM external_call WHERE run_id = :runId")
                .param("runId", runId)
                .query(Integer.class)
                .single();
        return Math.max(max == null ? 0 : max, RunLimits.MODEL_ROUNDS) + 1;
    }

    /** 插入带 tool_name + supplement_attempt_id 的 RESERVED 调用（阶段⑤ MCP/网页补查）。 */
    public long insertReserved(String runId, int stepNo, String callKind, String provider,
            String toolName, String supplementAttemptId, String requestSha256, String requestSummaryJson) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO external_call
                    (run_id, step_no, call_kind, provider, tool_name, supplement_attempt_id,
                     request_sha256, request_summary, send_state)
                VALUES (:runId, :stepNo, :callKind, :provider, :toolName, :supplementAttemptId,
                        :requestSha256, :requestSummary, 'RESERVED')
                """)
                .param("runId", runId)
                .param("stepNo", stepNo)
                .param("callKind", callKind)
                .param("provider", provider)
                .param("toolName", toolName, Types.VARCHAR)
                .param("supplementAttemptId", supplementAttemptId, Types.VARCHAR)
                .param("requestSha256", requestSha256)
                .param("requestSummary", requestSummaryJson, Types.VARCHAR)
                .update(keyHolder, "id");
        return keyHolder.getKey().longValue();
    }

    /** RESERVED → SENDING，记发送时间。 */
    public int markSending(long id) {
        return db.sql("""
                UPDATE external_call
                   SET send_state = 'SENDING', sent_at = CURRENT_TIMESTAMP(3)
                 WHERE id = :id AND send_state = 'RESERVED'
                """)
                .param("id", id)
                .update();
    }

    /** SENDING → DONE，写响应、用量、延迟、费用。 */
    public int markDone(long id, String responsePayload, String responseSha256, String usageJson,
            Integer latencyMs, Long costMicro, String costCurrency, boolean costKnown,
            String providerRequestId, String providerResponseId) {
        return db.sql("""
                UPDATE external_call
                   SET send_state = 'DONE',
                       response_payload = :responsePayload,
                       response_sha256 = :responseSha256,
                       usage_json = :usageJson,
                       latency_ms = :latencyMs,
                       cost_estimate_micro = :costMicro,
                       cost_currency = :costCurrency,
                       cost_known = :costKnown,
                       provider_request_id = :providerRequestId,
                       provider_response_id = :providerResponseId,
                       completed_at = CURRENT_TIMESTAMP(3)
                 WHERE id = :id AND send_state = 'SENDING'
                """)
                .param("id", id)
                .param("responsePayload", responsePayload, Types.VARCHAR)
                .param("responseSha256", responseSha256)
                .param("usageJson", usageJson, Types.VARCHAR)
                .param("latencyMs", latencyMs, Types.INTEGER)
                .param("costMicro", costMicro, Types.BIGINT)
                .param("costCurrency", costCurrency, Types.VARCHAR)
                .param("costKnown", costKnown)
                .param("providerRequestId", providerRequestId, Types.VARCHAR)
                .param("providerResponseId", providerResponseId, Types.VARCHAR)
                .update();
    }

    /** SENDING → FAILED，记错误，completed_at。 */
    public int markFailed(long id, String errorCode, String errorMessage) {
        return db.sql("""
                UPDATE external_call
                   SET send_state = 'FAILED', error_code = :errorCode, error_message = :errorMessage,
                       completed_at = CURRENT_TIMESTAMP(3)
                 WHERE id = :id AND send_state = 'SENDING'
                """)
                .param("id", id)
                .param("errorCode", errorCode)
                .param("errorMessage", errorMessage)
                .update();
    }

    /** SENDING → UNCERTAIN，记错误；保持预算预留，不设 completed_at。 */
    public int markUncertain(long id, String errorCode, String errorMessage) {
        return db.sql("""
                UPDATE external_call
                   SET send_state = 'UNCERTAIN', error_code = :errorCode, error_message = :errorMessage
                 WHERE id = :id AND send_state = 'SENDING'
                """)
                .param("id", id)
                .param("errorCode", errorCode)
                .param("errorMessage", errorMessage)
                .update();
    }

    /** SENDING → UNCERTAIN（按 run 批量；重启恢复用：崩溃窗口遗留的「已标记发送、未记录结果」调用，结果不明）。 */
    public int markSendingAsUncertainByRun(String runId, String errorCode, String errorMessage) {
        return db.sql("""
                UPDATE external_call
                   SET send_state = 'UNCERTAIN', error_code = :errorCode, error_message = :errorMessage
                 WHERE run_id = :runId AND send_state = 'SENDING'
                """)
                .param("runId", runId)
                .param("errorCode", errorCode)
                .param("errorMessage", errorMessage)
                .update();
    }

    /** UNCERTAIN → DONE：补记核对后的实际响应、用量与费用。 */
    public int confirmDone(long id, String responsePayload, String responseSha256,
            String usageJson, Long costMicro) {
        return db.sql("""
                UPDATE external_call
                   SET send_state = 'DONE',
                       response_payload = :responsePayload,
                       response_sha256 = :responseSha256,
                       usage_json = :usageJson,
                       cost_estimate_micro = :costMicro,
                       cost_currency = 'CNY',
                       cost_known = :costKnown,
                       error_code = NULL,
                       error_message = NULL,
                       completed_at = CURRENT_TIMESTAMP(3)
                 WHERE id = :id AND send_state = 'UNCERTAIN'
                """)
                .param("id", id)
                .param("responsePayload", responsePayload, Types.VARCHAR)
                .param("responseSha256", responseSha256)
                .param("usageJson", usageJson, Types.VARCHAR)
                .param("costMicro", costMicro, Types.BIGINT)
                .param("costKnown", costMicro != null)
                .update();
    }

    /** UNCERTAIN → FAILED（人工核对 CONFIRMED_NOT_SENT）：记错误，completed_at。 */
    public int confirmFailed(long id, String errorCode, String errorMessage) {
        return db.sql("""
                UPDATE external_call
                   SET send_state = 'FAILED', error_code = :errorCode, error_message = :errorMessage,
                       completed_at = CURRENT_TIMESTAMP(3)
                 WHERE id = :id AND send_state = 'UNCERTAIN'
                """)
                .param("id", id)
                .param("errorCode", errorCode)
                .param("errorMessage", errorMessage)
                .update();
    }

    /** 写人工核对记录（manual_call_review；conclusion 仅三类合法值由服务层保证）。 */
    public int insertManualReview(String id, long callId, String operator, String vendorBasis,
            String originalRequestSha256, String conclusion, boolean budgetReserveReleased, String note) {
        return db.sql("""
                INSERT INTO manual_call_review
                    (id, call_id, operator, vendor_basis, original_request_sha256,
                     conclusion, budget_reserve_released, note)
                VALUES (:id, :callId, :operator, :vendorBasis, :originalRequestSha256,
                        :conclusion, :budgetReserveReleased, :note)
                """)
                .param("id", id)
                .param("callId", callId)
                .param("operator", operator)
                .param("vendorBasis", vendorBasis)
                .param("originalRequestSha256", originalRequestSha256)
                .param("conclusion", conclusion)
                .param("budgetReserveReleased", budgetReserveReleased)
                .param("note", note, Types.VARCHAR)
                .update();
    }

    /** 运行是否存在发送状态未决（SENDING/UNCERTAIN）的调用（恢复服务保守转 PENDING 用）。 */
    public boolean hasPendingCalls(String runId) {
        Integer count = db.sql("""
                SELECT COUNT(*) FROM external_call
                 WHERE run_id = :runId AND send_state IN ('SENDING','UNCERTAIN')
                """)
                .param("runId", runId)
                .query(Integer.class)
                .single();
        return count != null && count > 0;
    }

    /** 按 run_id 查全部外部调用（/api/runs/{id}/calls，按 step_no 升序）。 */
    public List<ExternalCall> findCallsByRunId(String runId) {
        return db.sql("""
                SELECT id, run_id, step_no, call_kind, provider, tool_name,
                       request_sha256, send_state, response_payload, response_sha256,
                       reused_from_call_id, usage_json, latency_ms,
                       cost_estimate_micro, cost_currency, cost_known, error_code, error_message
                  FROM external_call
                 WHERE run_id = :runId
                 ORDER BY step_no
                """)
                .param("runId", runId)
                .query((rs, i) -> new ExternalCall(
                        rs.getLong("id"),
                        rs.getString("run_id"),
                        rs.getInt("step_no"),
                        rs.getString("call_kind"),
                        rs.getString("provider"),
                        rs.getString("tool_name"),
                        rs.getString("request_sha256"),
                        rs.getString("send_state"),
                        rs.getString("response_payload"),
                        rs.getString("response_sha256"),
                        nullableLong(rs.getObject("reused_from_call_id")),
                        rs.getString("usage_json"),
                        nullableInt(rs.getObject("latency_ms")),
                        nullableLong(rs.getObject("cost_estimate_micro")),
                        rs.getString("cost_currency"),
                        rs.getBoolean("cost_known"),
                        rs.getString("error_code"),
                        rs.getString("error_message")))
                .list();
    }

    private static Long nullableLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private static Integer nullableInt(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }
}
