package com.contractreview.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;

/**
 * 预算流水 Repository（JdbcClient 手写 SQL）。
 *
 * <p>负责表：{@code budget_ledger}（预算账户单例在 {@code budget_account}，见
 * {@link ConfigRepository}）。</p>
 *
 * <p>金额约定：BIGINT 微单位（1 CNY = 1,000,000）；预留为正、释放为负；
 * 费用未知时 cost_known=0 且金额为 NULL，禁止写 0。</p>
 */
@Repository
public class BudgetRepository {

    private final JdbcClient db;

    public BudgetRepository(JdbcClient db) {
        this.db = db;
    }

    /** 写一条预算流水（RESERVE 为正 / RELEASE 为负 / SPEND 结算 / ADJUST 调整）。 */
    public int insertLedger(String runId, Long callId, String entryType, long amountMicro,
            long balanceAfterMicro, String note) {
        return db.sql("""
                INSERT INTO budget_ledger
                    (run_id, call_id, entry_type, amount_micro, balance_after_micro, note)
                VALUES (:runId, :callId, :entryType, :amountMicro, :balanceAfterMicro, :note)
                """)
                .param("runId", runId, Types.VARCHAR)
                .param("callId", callId, Types.BIGINT)
                .param("entryType", entryType)
                .param("amountMicro", amountMicro)
                .param("balanceAfterMicro", balanceAfterMicro)
                .param("note", note, Types.VARCHAR)
                .update();
    }

    /** 更新预算账户的预留额（与 SELECT ... FOR UPDATE 同事务）。 */
    public int updateReserved(long newReservedMicro) {
        return db.sql("UPDATE budget_account SET reserved_micro = :reserved WHERE id = 1")
                .param("reserved", newReservedMicro)
                .update();
    }

    /** 更新预算账户的已用额（结算时）。 */
    public int updateSpent(long newSpentMicro) {
        return db.sql("UPDATE budget_account SET spent_micro = :spent WHERE id = 1")
                .param("spent", newSpentMicro)
                .update();
    }

    /** 未知费用调用计数 +1（费用未知时，不写具体金额，单独计数）。 */
    public int incrementUnknownCostCalls() {
        return db.sql("UPDATE budget_account SET unknown_cost_calls = unknown_cost_calls + 1 WHERE id = 1")
                .update();
    }

    /**
     * 查某调用已预留金额（RESERVE 流水合计，人工核对释放/结算预留用）。
     *
     * @return 预留金额；无 RESERVE 流水（如 MCP 补查未预留预算）时返回 {@code null}
     */
    public Long findReservedMicro(long callId) {
        return db.sql("""
                SELECT SUM(amount_micro) FROM budget_ledger
                 WHERE call_id = :callId AND entry_type = 'RESERVE'
                """)
                .param("callId", callId)
                .query(Long.class)
                .optional()
                .orElse(null);
    }
}
