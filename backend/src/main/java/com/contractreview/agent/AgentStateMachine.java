package com.contractreview.agent;

import com.contractreview.persistence.RunRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 运行状态机（T2.5）。
 *
 * <p>合法迁移（需求 §5.3）：
 * {@code QUEUED → RUNNING → {AWAITING_APPROVAL, COMPLETED, FAILED, PENDING}}、
 * {@code AWAITING_APPROVAL → {COMPLETED, FAILED}}、
 * {@code PENDING → {RUNNING, COMPLETED, FAILED}}。</p>
 *
 * <p>每次迁移写 {@code run_status_history}；迁移用乐观锁
 * {@code UPDATE ... WHERE status = from} 强制，非法迁移由服务层拒绝（DB 无状态机约束）。</p>
 */
@Component
public class AgentStateMachine {

    /** 运行状态枚举（与 agent_run.status 的 ENUM 对齐）。 */
    public enum RunStatus { QUEUED, RUNNING, AWAITING_APPROVAL, COMPLETED, FAILED, PENDING }

    private final RunRepository runRepository;

    public AgentStateMachine(RunRepository runRepository) {
        this.runRepository = runRepository;
    }

    /** 判定迁移是否合法。 */
    public boolean canTransition(RunStatus from, RunStatus to) {
        if (from == null) {
            return false;
        }
        return switch (from) {
            case QUEUED -> to == RunStatus.RUNNING;
            case RUNNING -> to == RunStatus.AWAITING_APPROVAL
                    || to == RunStatus.COMPLETED
                    || to == RunStatus.FAILED
                    || to == RunStatus.PENDING;
            case AWAITING_APPROVAL -> to == RunStatus.COMPLETED || to == RunStatus.FAILED;
            case PENDING -> to == RunStatus.RUNNING
                    || to == RunStatus.COMPLETED
                    || to == RunStatus.FAILED;
            case COMPLETED, FAILED -> false; // 终态不可再迁移
        };
    }

    /**
     * 执行一次状态迁移：乐观锁更新 agent_run.status（WHERE status = from），
     * 成功后同事务写 run_status_history。
     *
     * @return 迁移是否成功（false 表示状态已被并发修改，调用方应放弃推进）
     * @throws IllegalArgumentException 非法迁移（编程错误）
     */
    @Transactional
    public boolean transition(String runId, RunStatus from, RunStatus to, String reason) {
        if (!canTransition(from, to)) {
            throw new IllegalArgumentException("非法状态迁移：" + from + " → " + to);
        }
        int updated = runRepository.updateStatus(runId, from.name(), to.name());
        if (updated == 0) {
            return false;
        }
        runRepository.insertStatusHistory(runId, from.name(), to.name(), reason);
        return true;
    }
}
