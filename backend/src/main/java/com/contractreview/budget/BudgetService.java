package com.contractreview.budget;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.persistence.BudgetRepository;
import com.contractreview.persistence.ConfigRepository;
import com.contractreview.persistence.ConfigRepository.BudgetAccount;
import org.springframework.stereotype.Service;

/**
 * 预算服务（T2.6）。
 *
 * <p>budget_account(id=1) 用 {@code SELECT ... FOR UPDATE} 串行化；预留/释放/结算写
 * budget_ledger；金额 BIGINT 微单位，未知费用 NULL 不写 0；调用前预算不足不发送。</p>
 *
 * <p>方法须在调用方事务内执行（FOR UPDATE 需行锁贯穿到提交）。</p>
 */
@Service
public class BudgetService {

    private final ConfigRepository configRepository;
    private final BudgetRepository budgetRepository;

    public BudgetService(ConfigRepository configRepository, BudgetRepository budgetRepository) {
        this.configRepository = configRepository;
        this.budgetRepository = budgetRepository;
    }

    /** 预留单次费用上限；费用未知时，仅无上限账户允许发送。 */
    public long reserve(String runId, Long callId, Long maximumCostMicro) {
        BudgetAccount acct = lockAccount();
        long amountMicro = maximumCostMicro == null ? 0L : maximumCostMicro;
        if (acct.limitMicro() != null) {
            if (maximumCostMicro == null) {
                throw new ConflictException(ErrorCode.BUDGET_EXCEEDED, "模型费用上限未知，未发送调用");
            }
            long unspent = Math.max(0L, acct.limitMicro() - acct.spentMicro());
            if (amountMicro > Math.max(0L, unspent - acct.reservedMicro())) {
                throw new ConflictException(ErrorCode.BUDGET_EXCEEDED, "预算不足，未发送调用");
            }
        }
        long newReserved = Math.addExact(acct.reservedMicro(), amountMicro);
        budgetRepository.updateReserved(newReserved);
        budgetRepository.insertLedger(runId, callId, "RESERVE", amountMicro, newReserved, "预算预留");
        return amountMicro;
    }

    /**
     * 释放预留（失败时）；预留为正、释放为负。
     *
     * <p>不做 {@code Math.max(0,...)} 钳位：账户预留少于待释放金额说明账实已漂移，
     * 宁可显式失败也不静默吞掉差额（流水与账户必须严格一致）。</p>
     */
    public void release(String runId, Long callId, long amountMicro) {
        BudgetAccount acct = lockAccount();
        if (acct.reservedMicro() < amountMicro) {
            throw new ConflictException(ErrorCode.BUDGET_EXCEEDED,
                    "预算预留余额不足，无法释放：" + amountMicro + " > " + acct.reservedMicro());
        }
        long newReserved = acct.reservedMicro() - amountMicro;
        budgetRepository.updateReserved(newReserved);
        budgetRepository.insertLedger(runId, callId, "RELEASE", -amountMicro, newReserved, "释放预留");
    }

    /** 结算：释放预留 + 记实际费用；实际费用未知（NULL）时不写 0，单独计未知费用。 */
    public void settle(String runId, Long callId, long reservedMicro, Long actualCostMicro) {
        BudgetAccount acct = lockAccount();
        if (acct.reservedMicro() < reservedMicro) {
            throw new ConflictException(ErrorCode.BUDGET_EXCEEDED,
                    "预算预留余额不足，无法结算：" + reservedMicro + " > " + acct.reservedMicro());
        }
        long newReserved = acct.reservedMicro() - reservedMicro;
        budgetRepository.updateReserved(newReserved);
        budgetRepository.insertLedger(runId, callId, "RELEASE", -reservedMicro, newReserved, "结算释放预留");

        if (actualCostMicro == null) {
            budgetRepository.incrementUnknownCostCalls();
        } else {
            long newSpent = Math.addExact(acct.spentMicro(), actualCostMicro);
            budgetRepository.updateSpent(newSpent);
            budgetRepository.insertLedger(runId, callId, "SPEND", actualCostMicro, newSpent, "实际费用结算");
        }
    }

    private BudgetAccount lockAccount() {
        return configRepository.findBudgetAccountForUpdate()
                .orElseThrow(() -> new IllegalStateException("预算账户不存在（id=1）"));
    }
}
