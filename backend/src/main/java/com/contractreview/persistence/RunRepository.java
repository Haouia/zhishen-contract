package com.contractreview.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 运行聚合 Repository（JdbcClient 手写 SQL）。
 *
 * <p>负责表：{@code agent_run}、{@code run_status_history}、{@code run_event}、
 * {@code review_task}、{@code question_task}、{@code question_task_contract}、
 * {@code supplement_attempt}。</p>
 *
 * <p>{@code agent_run} 是审查/问答公共头（run_type 区分）；类型扩展表通过主键+外键
 * 保证一条运行只能有一种任务类型。</p>
 */
@Repository
public class RunRepository {

    /** 运行头信息（模型网关/context 端点查询五要素与状态）。 */
    public record RunHeader(
            String id, String runType, String status, String mode,
            String contractVersionId, String knowledgeBaseVersionId, String reviewRuleVersionId,
            String modelProfileId, String modelIdentifier, LocalDate queryDate) {}

    private final JdbcClient db;

    public RunRepository(JdbcClient db) {
        this.db = db;
    }

    /** 按 id 查运行头（五要素 + run_type/status/mode）。 */
    public java.util.Optional<RunHeader> findRunHeader(String runId) {
        return db.sql("""
                SELECT id, run_type, status, mode, contract_version_id, knowledge_base_version_id,
                       review_rule_version_id, model_profile_id, model_identifier, query_date
                  FROM agent_run
                 WHERE id = :runId
                """)
                .param("runId", runId)
                .query((rs, i) -> new RunHeader(
                        rs.getString("id"),
                        rs.getString("run_type"),
                        rs.getString("status"),
                        rs.getString("mode"),
                        rs.getString("contract_version_id"),
                        rs.getString("knowledge_base_version_id"),
                        rs.getString("review_rule_version_id"),
                        rs.getString("model_profile_id"),
                        rs.getString("model_identifier"),
                        rs.getObject("query_date", LocalDate.class)))
                .optional();
    }

    /** 插入 agent_run（status=QUEUED，含五要素 + request_sha256 + queue_position）。 */
    public int insertRun(String id, String runType, String mode,
            String contractVersionId, String knowledgeBaseVersionId, String reviewRuleVersionId,
            String modelProfileId, String modelIdentifier, LocalDate queryDate,
            String requestSha256) {
        // 原子分配全局递增入队序号（V4 序列表）：单行 UPDATE 行锁 + LAST_INSERT_ID
        // 在同一连接内返回刚递增的值，保证并发下 queue_position 唯一单调。调用方
        // RunCoordinator.createRun 已 @Transactional，两条语句共享事务连接。
        db.sql("""
                UPDATE agent_run_sequence
                   SET next_value = LAST_INSERT_ID(next_value + 1)
                 WHERE seq_name = 'queue_position'
                """).update();
        long position = db.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
        return db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, contract_version_id, knowledge_base_version_id,
                     review_rule_version_id, model_profile_id, model_identifier, query_date,
                     request_sha256, queue_position)
                VALUES (:id, :runType, 'QUEUED', :mode, :contractVersionId, :knowledgeBaseVersionId,
                        :reviewRuleVersionId, :modelProfileId, :modelIdentifier, :queryDate,
                        :requestSha256, :position)
                """)
                .param("id", id)
                .param("runType", runType)
                .param("mode", mode)
                .param("contractVersionId", contractVersionId, Types.VARCHAR)
                .param("knowledgeBaseVersionId", knowledgeBaseVersionId)
                .param("reviewRuleVersionId", reviewRuleVersionId, Types.VARCHAR)
                .param("modelProfileId", modelProfileId, Types.VARCHAR)
                .param("modelIdentifier", modelIdentifier)
                .param("queryDate", queryDate)
                .param("requestSha256", requestSha256)
                .param("position", position)
                .update();
    }

    /** 插入 review_task 扩展表。 */
    public int insertReviewTask(String runId, String partyName, String partyRole,
            String contentConfirmationId, String partyConfirmationId) {
        return db.sql("""
                INSERT INTO review_task
                    (run_id, party_name, party_role, content_confirmation_id, party_confirmation_id)
                VALUES (:runId, :partyName, :partyRole, :contentConfirmationId, :partyConfirmationId)
                """)
                .param("runId", runId)
                .param("partyName", partyName)
                .param("partyRole", partyRole)
                .param("contentConfirmationId", contentConfirmationId)
                .param("partyConfirmationId", partyConfirmationId)
                .update();
    }

    /** 插入 question_task 扩展表。 */
    public int insertQuestionTask(String runId, String questionText, String scopeMode, String relatedRunId) {
        return db.sql("""
                INSERT INTO question_task (run_id, question_text, scope_mode, related_run_id)
                VALUES (:runId, :questionText, :scopeMode, :relatedRunId)
                """)
                .param("runId", runId)
                .param("questionText", questionText)
                .param("scopeMode", scopeMode)
                .param("relatedRunId", relatedRunId, Types.VARCHAR)
                .update();
    }

    /** 插入问答任务选定的合同版本范围（selection_order 1 起，≤10）。 */
    public int insertQuestionTaskContract(String runId, String contractVersionId,
            String selectionKind, int selectionOrder) {
        return db.sql("""
                INSERT INTO question_task_contract
                    (run_id, contract_version_id, selection_kind, selection_order)
                VALUES (:runId, :contractVersionId, :selectionKind, :selectionOrder)
                """)
                .param("runId", runId)
                .param("contractVersionId", contractVersionId)
                .param("selectionKind", selectionKind)
                .param("selectionOrder", selectionOrder)
                .update();
    }

    /** 查问答任务选定的合同版本范围（按 selection_order 升序）。 */
    public List<String> findQuestionContractVersionIds(String runId) {
        return db.sql("""
                SELECT contract_version_id FROM question_task_contract
                 WHERE run_id = :runId ORDER BY selection_order
                """)
                .param("runId", runId)
                .query(String.class)
                .list();
    }

    /** 问答任务扩展（问题文本 + 范围模式 + 关联原任务）。 */
    public record QuestionTask(String questionText, String scopeMode, String relatedRunId) {}

    /** 查问答任务扩展信息。 */
    public java.util.Optional<QuestionTask> findQuestionTask(String runId) {
        return db.sql("""
                SELECT question_text, scope_mode, related_run_id FROM question_task WHERE run_id = :runId
                """)
                .param("runId", runId)
                .query((rs, i) -> new QuestionTask(
                        rs.getString("question_text"),
                        rs.getString("scope_mode"),
                        rs.getString("related_run_id")))
                .optional();
    }

    /** 乐观锁更新状态（WHERE status = fromStatus），并维护 started_at/finished_at。 */
    public int updateStatus(String runId, String fromStatus, String toStatus) {
        return db.sql("""
                UPDATE agent_run
                   SET status = :toStatus,
                       started_at = CASE WHEN :toStatus = 'RUNNING'
                                         THEN COALESCE(started_at, CURRENT_TIMESTAMP(3))
                                         ELSE started_at END,
                       finished_at = CASE WHEN :toStatus IN ('COMPLETED','FAILED')
                                          THEN COALESCE(finished_at, CURRENT_TIMESTAMP(3))
                                          ELSE finished_at END
                 WHERE id = :runId AND status = :fromStatus
                """)
                .param("toStatus", toStatus)
                .param("fromStatus", fromStatus)
                .param("runId", runId)
                .update();
    }

    /** 写 run_status_history（每次状态迁移一条；from_status 可为空）。 */
    public int insertStatusHistory(String runId, String fromStatus, String toStatus, String reason) {
        return db.sql("""
                INSERT INTO run_status_history (run_id, from_status, to_status, reason, changed_by)
                VALUES (:runId, :fromStatus, :toStatus, :reason, 'system')
                """)
                .param("runId", runId)
                .param("fromStatus", fromStatus, Types.VARCHAR)
                .param("toStatus", toStatus)
                .param("reason", reason)
                .update();
    }

    /** 按 queue_position 升序取 QUEUED 运行（供执行槽提升；NULL position 排最后）。 */
    public List<String> findQueuedRunIdsOrderByQueuePosition(int limit) {
        return db.sql("""
                SELECT id FROM agent_run
                 WHERE status = 'QUEUED'
                 ORDER BY queue_position IS NULL, queue_position ASC, created_at ASC
                 LIMIT :limit
                """)
                .param("limit", limit)
                .query(String.class)
                .list();
    }

    /**
     * 模型轮次 +1（T2.5）：{@code WHERE model_rounds < :limit} 用受影响行数强制，上限见
     * {@link com.contractreview.agent.RunLimits#MODEL_ROUNDS}（单一事实源）。
     *
     * @return 是否成功（受影响行数 = 1）；false 表示已达上限，调用方须返回 LIMIT_EXCEEDED
     */
    public boolean tryIncrementModelRounds(String runId) {
        return db.sql("""
                UPDATE agent_run SET model_rounds = model_rounds + 1
                 WHERE id = :runId AND model_rounds < :limit
                """)
                .param("runId", runId)
                .param("limit", com.contractreview.agent.RunLimits.MODEL_ROUNDS)
                .update() == 1;
    }

    /** 工具调用 +1 同时记录执行尝试，上限 {@link com.contractreview.agent.RunLimits#TOOL_CALLS}。 */
    @Transactional
    public boolean tryStartToolCall(String runId, String tool) {
        int updated = db.sql("""
                UPDATE agent_run SET tool_calls = tool_calls + 1
                 WHERE id = :runId AND tool_calls < :limit
                """)
                .param("runId", runId)
                .param("limit", com.contractreview.agent.RunLimits.TOOL_CALLS)
                .update();
        if (updated == 0) {
            return false;
        }
        insertRunEvent(runId, "TOOL_CALL", tool, "INFO", "调用工具：" + tool, null);
        return true;
    }

    /** 结构重试 +1，上限 {@link com.contractreview.agent.RunLimits#STRUCTURE_RETRIES}。 */
    public boolean tryIncrementStructureRetries(String runId) {
        return db.sql("""
                UPDATE agent_run SET structure_retries = structure_retries + 1
                 WHERE id = :runId AND structure_retries < :limit
                """)
                .param("runId", runId)
                .param("limit", com.contractreview.agent.RunLimits.STRUCTURE_RETRIES)
                .update() == 1;
    }

    /**
     * 模型轮次退费（发送前扣减 + 失败退费，M6）。
     *
     * <p>只回退明确失败（未产生费用）的预扣；UNCERTAIN 可能已计费不退（与「禁止自动重发」
     * 一致）。{@code model_rounds > 0} 保证不会退成负数。</p>
     *
     * @return 是否退费成功（受影响行数 = 1）；false 表示计数已为 0
     */
    public boolean decrementModelRounds(String runId) {
        return db.sql("""
                UPDATE agent_run SET model_rounds = model_rounds - 1
                 WHERE id = :runId AND model_rounds > 0
                """)
                .param("runId", runId)
                .update() == 1;
    }

    /** 工具调用退费（语义同 {@link #decrementModelRounds}）。 */
    public boolean decrementToolCalls(String runId) {
        return db.sql("""
                UPDATE agent_run SET tool_calls = tool_calls - 1
                 WHERE id = :runId AND tool_calls > 0
                """)
                .param("runId", runId)
                .update() == 1;
    }

    /** 结构重试退费（语义同 {@link #decrementModelRounds}）。 */
    public boolean decrementStructureRetries(String runId) {
        return db.sql("""
                UPDATE agent_run SET structure_retries = structure_retries - 1
                 WHERE id = :runId AND structure_retries > 0
                """)
                .param("runId", runId)
                .update() == 1;
    }

    /**
     * 补查搜索计数 +1，按运行类型限制 MCP 与网页搜索合计。
     *
     * @return 是否成功（受影响行数 = 1）；false 表示已达上限，调用方须跳过补查（LIMIT_EXCEEDED）
     */
    public boolean tryIncrementMcpSearch(String runId) {
        return db.sql("""
                UPDATE agent_run SET mcp_search_count = mcp_search_count + 1
                 WHERE id = :runId AND (mcp_search_count + web_search_count)
                     < CASE WHEN run_type = 'REVIEW' THEN :reviewLimit ELSE :questionLimit END
                """)
                .param("runId", runId)
                .param("reviewLimit", com.contractreview.agent.RunLimits.REVIEW_SEARCHES)
                .param("questionLimit", com.contractreview.agent.RunLimits.SEARCHES)
                .update() == 1;
    }

    /** 在补查预留事务内锁定运行，避免同一审查议题被并发重复发送。 */
    public boolean lockRunningReview(String runId) {
        return db.sql("""
                SELECT id FROM agent_run WHERE id = :runId AND run_type = 'REVIEW'
                  AND mode = 'LIVE' AND status = 'RUNNING' FOR UPDATE
                """)
                .param("runId", runId).query(String.class).optional().isPresent();
    }

    /**
     * 补查获取计数 +1（T5.3），受 {@code (mcp_fetch_count + web_fetch_count) < 3} 强制。
     *
     * @return 是否成功（受影响行数 = 1）；false 表示已达上限，调用方须跳过补查（LIMIT_EXCEEDED）
     */
    public boolean tryIncrementMcpFetch(String runId) {
        return db.sql("""
                UPDATE agent_run SET mcp_fetch_count = mcp_fetch_count + 1
                 WHERE id = :runId AND (mcp_fetch_count + web_fetch_count) < :limit
                """)
                .param("runId", runId)
                .param("limit", com.contractreview.agent.RunLimits.FETCHES)
                .update() == 1;
    }

    /**
     * 官方网页搜索计数 +1（阶段⑥ M5），受 {@code (mcp_search_count + web_search_count) < 2} 强制。
     *
     * @return 是否成功（受影响行数 = 1）；false 表示已达上限，调用方须跳过补查（LIMIT_EXCEEDED）
     */
    public boolean tryIncrementWebSearch(String runId) {
        return db.sql("""
                UPDATE agent_run SET web_search_count = web_search_count + 1
                 WHERE id = :runId AND (mcp_search_count + web_search_count) < :limit
                """)
                .param("runId", runId)
                .param("limit", com.contractreview.agent.RunLimits.SEARCHES)
                .update() == 1;
    }

    /**
     * 官方网页获取计数 +1（阶段⑥ M5），受 {@code (mcp_fetch_count + web_fetch_count) < 3} 强制。
     *
     * @return 是否成功（受影响行数 = 1）；false 表示已达上限，调用方须跳过补查（LIMIT_EXCEEDED）
     */
    public boolean tryIncrementWebFetch(String runId) {
        return db.sql("""
                UPDATE agent_run SET web_fetch_count = web_fetch_count + 1
                 WHERE id = :runId AND (mcp_fetch_count + web_fetch_count) < :limit
                """)
                .param("runId", runId)
                .param("limit", com.contractreview.agent.RunLimits.FETCHES)
                .update() == 1;
    }

    /** 按状态查运行 id 列表（恢复服务按状态分场景）。 */
    public List<String> findRunIdsByStatus(String status) {
        return db.sql("""
                SELECT id FROM agent_run WHERE status = :status ORDER BY created_at
                """)
                .param("status", status)
                .query(String.class)
                .list();
    }

    /** 查运行检查点引用（LangGraph thread_id / checkpoint_ref）。 */
    public java.util.Optional<String> findCheckpointRef(String runId) {
        return db.sql("SELECT checkpoint_ref FROM agent_run WHERE id = :runId")
                .param("runId", runId)
                .query(String.class)
                .optional();
    }

    /** 更新检查点引用（运行中由 Python agent 回填）。 */
    public int updateCheckpointRef(String runId, String checkpointRef) {
        return db.sql("UPDATE agent_run SET checkpoint_ref = :checkpointRef WHERE id = :runId")
                .param("runId", runId)
                .param("checkpointRef", checkpointRef, Types.VARCHAR)
                .update();
    }

    /** 记录错误码与消息（失败留档，不泄露堆栈）。 */
    public int updateError(String runId, String errorCode, String errorMessage) {
        return db.sql("""
                UPDATE agent_run SET error_code = :errorCode, error_message = :errorMessage
                 WHERE id = :runId
                """)
                .param("runId", runId)
                .param("errorCode", errorCode)
                .param("errorMessage", errorMessage, Types.VARCHAR)
                .update();
    }

    /** 运行完整详情（/api/runs/{id} 查询）。 */
    public record RunDetail(
            String id, String runType, String status, String mode,
            String contractVersionId, String knowledgeBaseVersionId, String reviewRuleVersionId,
            String modelProfileId, String modelIdentifier, LocalDate queryDate, String requestSha256,
            String checkpointRef, Integer queuePosition, int modelRounds, int toolCalls,
            int structureRetries, int mcpSearchCount, int webSearchCount, int mcpFetchCount,
            int webFetchCount, Long inputTokens, Long outputTokens, Long totalTokens, Long elapsedMs,
            Long costEstimateMicro, String costCurrency, boolean costKnown,
            String errorCode, String errorMessage, LocalDateTime createdAt, LocalDateTime startedAt,
            LocalDateTime finishedAt) {}

    /** 运行事件（/api/runs/{id}/events 查询）。 */
    public record RunEvent(long id, String runId, int seqNo, String eventType, String toolName,
            String status, String message, String detailsJson, Integer elapsedMs, LocalDateTime createdAt) {}

    /** 按 id 查运行完整详情。 */
    public java.util.Optional<RunDetail> findRunById(String runId) {
        return db.sql("""
                SELECT id, run_type, status, mode, contract_version_id, knowledge_base_version_id,
                       review_rule_version_id, model_profile_id, model_identifier, query_date,
                       request_sha256, checkpoint_ref, queue_position, model_rounds, tool_calls,
                       structure_retries, mcp_search_count, web_search_count, mcp_fetch_count,
                       web_fetch_count,
                       COALESCE(u.input_tokens, r.input_tokens) AS input_tokens,
                       COALESCE(u.output_tokens, r.output_tokens) AS output_tokens,
                       COALESCE(u.input_tokens + u.output_tokens, r.total_tokens) AS total_tokens,
                       elapsed_ms,
                       cost_estimate_micro, cost_currency, cost_known, error_code, error_message,
                       created_at, started_at, finished_at
                  FROM agent_run r
                  CROSS JOIN (
                      SELECT CASE WHEN COUNT(prompt) = COUNT(*) THEN SUM(prompt) END AS input_tokens,
                             CASE WHEN COUNT(completion) = COUNT(*) THEN SUM(completion) END AS output_tokens
                        FROM (
                            SELECT JSON_VALUE(usage_json, '$.input_tokens' RETURNING UNSIGNED) AS prompt,
                                   JSON_VALUE(usage_json, '$.output_tokens' RETURNING UNSIGNED) AS completion
                              FROM external_call
                             WHERE run_id = :runId AND call_kind = 'MODEL' AND send_state = 'DONE'
                               AND reused_from_call_id IS NULL
                        ) model_usage
                  ) u
                 WHERE r.id = :runId
                """)
                .param("runId", runId)
                .query((rs, i) -> new RunDetail(
                        rs.getString("id"),
                        rs.getString("run_type"),
                        rs.getString("status"),
                        rs.getString("mode"),
                        rs.getString("contract_version_id"),
                        rs.getString("knowledge_base_version_id"),
                        rs.getString("review_rule_version_id"),
                        rs.getString("model_profile_id"),
                        rs.getString("model_identifier"),
                        rs.getObject("query_date", LocalDate.class),
                        rs.getString("request_sha256"),
                        rs.getString("checkpoint_ref"),
                        nullableInt(rs.getObject("queue_position")),
                        rs.getInt("model_rounds"),
                        rs.getInt("tool_calls"),
                        rs.getInt("structure_retries"),
                        rs.getInt("mcp_search_count"),
                        rs.getInt("web_search_count"),
                        rs.getInt("mcp_fetch_count"),
                        rs.getInt("web_fetch_count"),
                        nullableLong(rs.getObject("input_tokens")),
                        nullableLong(rs.getObject("output_tokens")),
                        nullableLong(rs.getObject("total_tokens")),
                        nullableLong(rs.getObject("elapsed_ms")),
                        nullableLong(rs.getObject("cost_estimate_micro")),
                        rs.getString("cost_currency"),
                        rs.getBoolean("cost_known"),
                        rs.getString("error_code"),
                        rs.getString("error_message"),
                        rs.getObject("created_at", LocalDateTime.class),
                        rs.getObject("started_at", LocalDateTime.class),
                        rs.getObject("finished_at", LocalDateTime.class)))
                .optional();
    }

    /** 合并已有状态历史与工具事件，按发生时间生成运行时间线。 */
    public List<RunEvent> findEventsByRunId(String runId) {
        return db.sql("""
                WITH timeline AS (
                    SELECT CAST(id AS SIGNED) AS id, run_id, seq_no AS event_order, 0 AS source_order,
                           event_type, tool_name, status, message, details_json, elapsed_ms, created_at
                      FROM run_event WHERE run_id = :runId
                    UNION ALL
                    SELECT -CAST(id AS SIGNED), run_id, id, 1, 'RUN_STATUS', NULL,
                           CASE WHEN to_status = 'FAILED' THEN 'ERROR' ELSE 'INFO' END,
                           CONCAT(COALESCE(CONCAT(from_status, ' → '), ''), to_status,
                                  COALESCE(CONCAT(' · ', reason), '')),
                           NULL, NULL, changed_at
                      FROM run_status_history WHERE run_id = :runId
                )
                SELECT id, run_id, event_type, tool_name, status, message, details_json, elapsed_ms, created_at,
                       ROW_NUMBER() OVER (ORDER BY created_at, source_order, event_order) AS seq_no
                  FROM timeline ORDER BY seq_no
                """)
                .param("runId", runId)
                .query((rs, i) -> new RunEvent(
                        rs.getLong("id"),
                        rs.getString("run_id"),
                        rs.getInt("seq_no"),
                        rs.getString("event_type"),
                        rs.getString("tool_name"),
                        rs.getString("status"),
                        rs.getString("message"),
                        rs.getString("details_json"),
                        nullableInt(rs.getObject("elapsed_ms")),
                        rs.getObject("created_at", LocalDateTime.class)))
                .list();
    }

    /**
     * 记录运行事件（阶段⑤ T5.2：MCP 连接 tools/list 落证、补查工具调用审计）。
     *
     * <p>{@code seq_no} 按 {@code run_id} 内自增：独立事务内先锁 {@code agent_run} 父行再
     * MAX+1，避免并发插入撞 {@code uk_re_run_seq} 唯一键变成 500。
     * {@code event_type/tool_name/status} 取值见 {@code run_event} 枚举，调用方保证合法。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int recordRunEvent(String runId, String eventType, String toolName, String status,
            String message, String detailsJson) {
        db.sql("SELECT id FROM agent_run WHERE id = :runId FOR UPDATE")
                .param("runId", runId)
                .query(String.class)
                .optional();
        return insertRunEvent(runId, eventType, toolName, status, message, detailsJson);
    }

    /** 由持有 agent_run 父行锁的事务分配序号。 */
    private int insertRunEvent(String runId, String eventType, String toolName, String status,
            String message, String detailsJson) {
        Integer max = db.sql("SELECT COALESCE(MAX(seq_no), 0) FROM run_event WHERE run_id = :runId")
                .param("runId", runId)
                .query(Integer.class)
                .single();
        int seq = (max == null ? 0 : max) + 1;
        return db.sql("""
                INSERT INTO run_event
                    (run_id, seq_no, event_type, tool_name, status, message, details_json)
                VALUES (:runId, :seq, :eventType, :toolName, :status, :message, :detailsJson)
                """)
                .param("runId", runId)
                .param("seq", seq)
                .param("eventType", eventType)
                .param("toolName", toolName, Types.VARCHAR)
                .param("status", status)
                .param("message", message)
                .param("detailsJson", detailsJson, Types.VARCHAR)
                .update();
    }

    private static Long nullableLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private static Integer nullableInt(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }
}
