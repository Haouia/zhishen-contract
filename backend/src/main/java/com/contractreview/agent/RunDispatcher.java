package com.contractreview.agent;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.persistence.RunRepository;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.AgentResult;
import com.contractreview.service.ReviewClauseLegalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * 运行调度器（T2.5/T2.4）。
 *
 * <p>持槽后 QUEUED → RUNNING，经 {@code PythonClient} 调 {@code POST /internal/agent/start}
 * （thread_id=runId 幂等，同步阻塞至 INTERRUPTED/COMPLETED/FAILED）；
 * 释放槽或按状态推进。先 MySQL 提交、后恢复 LangGraph（AC-MOD-006）。</p>
 *
 * <p>槽获取与 QUEUED→RUNNING 迁移在调用线程同步完成，{@code agent/start}（阻塞调用）
 * 提交到固定 2 线程池执行，使「同时创建 3 任务」可稳定呈现 2 RUNNING + 1 QUEUED。</p>
 */
@Component
public class RunDispatcher {

    private static final Logger log = LoggerFactory.getLogger(RunDispatcher.class);
    private static final int PROMOTE_BATCH = 100;

    private final ExecutionSlotManager slotManager;
    private final AgentStateMachine stateMachine;
    private final RunRepository runRepository;
    private final PythonClient pythonClient;
    private final ReviewClauseLegalService clauseLegal;

    /** 后台执行线程池，容量与执行槽一致（daemon，不阻止 JVM 退出）。 */
    private final ExecutorService executor = Executors.newFixedThreadPool(
            ExecutionSlotManager.SLOT_CAPACITY, r -> {
                Thread t = new Thread(r, "run-dispatcher");
                t.setDaemon(true);
                return t;
            });

    public RunDispatcher(ExecutionSlotManager slotManager, AgentStateMachine stateMachine,
            RunRepository runRepository, PythonClient pythonClient, ReviewClauseLegalService clauseLegal) {
        this.slotManager = slotManager;
        this.stateMachine = stateMachine;
        this.runRepository = runRepository;
        this.pythonClient = pythonClient;
        this.clauseLegal = clauseLegal;
    }

    /**
     * 调度单个 QUEUED 运行：取槽（仅绑定 RUNNING）→ QUEUED→RUNNING → 后台执行 agent/start；
     * 槽满则跳过（保持 QUEUED）。
     *
     * @return 是否成功取槽并开始执行
     */
    public boolean dispatch(String runId) {
        if (!slotManager.tryAcquire()) {
            log.debug("执行槽已满，run {} 保持 QUEUED", runId);
            return false;
        }
        boolean started = stateMachine.transition(runId,
                AgentStateMachine.RunStatus.QUEUED, AgentStateMachine.RunStatus.RUNNING,
                "执行槽分配，开始运行");
        if (!started) {
            slotManager.release(); // 状态已被并发修改，归还槽
            return false;
        }
        // thread_id=runId 固定，回填检查点引用（重启恢复据此外理 RUNNING/COMPLETED）
        runRepository.updateCheckpointRef(runId, runId);
        try {
            executor.submit(() -> executeRun(runId));
        } catch (RejectedExecutionException e) {
            // 线程池已关闭（JVM 停机）：归还槽，避免槽泄漏；run 保持 RUNNING，
            // 由下次启动的 RecoveryService.recoverRunning 按检查点恢复（设计路径）。
            slotManager.release();
            log.error("run {} 提交执行线程池被拒（池已关闭），已归还执行槽：{}", runId, e.getMessage());
            return false;
        }
        log.info("run {} 已入执行槽并启动（QUEUED→RUNNING）", runId);
        return true;
    }

    /**
     * 按 queue_position 提升 QUEUED 运行，直至槽满或队列清空。
     *
     * <p>并发安全由 {@link #dispatch} 内 {@code QUEUED→RUNNING} 乐观锁保证：多个线程
     * （槽释放、任务创建、启动恢复）同时提升/调度同一任务时，仅一个线程迁移成功，
     * 其余归还槽并跳过，不会重复执行。</p>
     */
    public void promoteQueued() {
        List<String> queued = runRepository.findQueuedRunIdsOrderByQueuePosition(PROMOTE_BATCH);
        for (String runId : queued) {
            if (slotManager.availableSlots() == 0) {
                return;
            }
            dispatch(runId);
        }
    }

    /**
     * 决定落库后异步 resume 排空 interrupt（T4.3：先落库后恢复图）。
     *
     * <p>不占执行槽（apply_node 仅调网关幂等返回版本，无模型调用）；resume 失败仅记日志，
     * 业务已完整（决定与子版本均已在 MySQL 提交）。</p>
     */
    public void resumeAfterDecision(String runId, List<String> accepted) {
        try {
            executor.submit(() -> {
                try {
                    AgentResult result = pythonClient.agentResume(runId, accepted);
                    log.info("run {} resume 排空结果：{}", runId, result == null ? "null" : result.status());
                } catch (Exception e) {
                    // 降级设计：决定已落库，resume 仅排空图状态；失败不回滚业务（幂等）
                    log.warn("run {} 决定已落库，resume 排空失败（业务已完整）：{}", runId, e.getMessage());
                }
            });
        } catch (RejectedExecutionException e) {
            // 无执行槽占用，拒绝时仅告警；下次恢复时 COMPLETED run 会重试排空（幂等）
            log.warn("run {} resume 提交被拒（线程池已关闭），待下次恢复重试：{}", runId, e.getMessage());
        }
    }

    /**
     * 恢复一个 RUNNING 运行（重启恢复）：占槽（不做 QUEUED→RUNNING 迁移）→ 后台 agent/start
     * （thread_id=runId 幂等）→ 据返回推进 → 归还槽。槽满返回 false，调用方下次再试。
     */
    public boolean rerun(String runId) {
        if (!slotManager.tryAcquire()) {
            return false;
        }
        try {
            executor.submit(() -> executeRun(runId));
        } catch (RejectedExecutionException e) {
            slotManager.release();
            log.error("run {} 恢复提交被拒（线程池已关闭），已归还执行槽：{}", runId, e.getMessage());
            return false;
        }
        return true;
    }

    private void executeRun(String runId) {
        try {
            AgentResult result = pythonClient.agentStart(runId);
            applyAgentResult(runId, result);
        } catch (ConflictException e) {
            // Python 不可达 / 校验失败等：转 FAILED（若 run 已被网关转 PENDING，则乐观锁忽略）
            log.error("run {} 执行异常，转 FAILED：{}", runId, e.getMessage());
            failIfStillRunning(runId, e.errorCode(), e.getMessage());
        } catch (Exception e) {
            log.error("run {} 执行异常，转 FAILED", runId, e);
            failIfStillRunning(runId, ErrorCode.INTERNAL_ERROR, e.getMessage());
        } finally {
            slotManager.release();
            // M1-2：槽释放后立即提升排队任务，避免 QUEUED 饿死（此前仅启动/恢复时提升，
            // 运行完成后释放的槽无人接管，导致排队任务永久停留在 QUEUED）。
            log.info("run {} 释放执行槽（空闲 {}），尝试提升排队任务", runId, slotManager.availableSlots());
            promoteQueued();
        }
    }

    /** 据 Python agent/start 返回状态推进运行。 */
    private void applyAgentResult(String runId, AgentResult result) {
        if (result == null || result.status() == null) {
            failIfStillRunning(runId, ErrorCode.INTERNAL_ERROR, "Agent 未返回有效终态");
            return;
        }
        switch (result.status()) {
            // 乐观锁：updated==0 表示状态已被并发侧修改（如网关转 PENDING），
            // 调用方必须放弃推进，避免覆盖他人的状态迁移。
            case "INTERRUPTED" -> {
                if (!clauseLegal.lookupBeforeApproval(runId)) return;
                boolean moved = stateMachine.transition(runId,
                        AgentStateMachine.RunStatus.RUNNING, AgentStateMachine.RunStatus.AWAITING_APPROVAL,
                        "Agent 提交修改候选，等待人工确认");
                if (!moved) {
                    log.warn("run {} 提交候选后状态已被并发修改，放弃 RUNNING→AWAITING_APPROVAL", runId);
                }
            }
            case "COMPLETED" -> {
                boolean moved = stateMachine.transition(runId,
                        AgentStateMachine.RunStatus.RUNNING, AgentStateMachine.RunStatus.COMPLETED,
                        "Agent 执行完成");
                if (!moved) {
                    log.warn("run {} 完成后状态已被并发修改，放弃 RUNNING→COMPLETED", runId);
                }
            }
            case "PENDING" -> log.info("run {} 由网关转 PENDING（发送结果不明），保持待人工核对", runId);
            case "FAILED" -> failIfStillRunning(runId, ErrorCode.INTERNAL_ERROR, result.error());
            default -> failIfStillRunning(runId, ErrorCode.INTERNAL_ERROR,
                    "Agent 返回未知状态：" + result.status());
        }
    }

    /** RUNNING → FAILED 并记错误（乐观锁：若状态已被并发修改则忽略，避免覆盖 PENDING 等）。 */
    private void failIfStillRunning(String runId, ErrorCode errorCode, String message) {
        boolean moved = stateMachine.transition(runId,
                AgentStateMachine.RunStatus.RUNNING, AgentStateMachine.RunStatus.FAILED,
                "执行失败：" + (message == null ? errorCode.defaultMessage() : message));
        if (moved) {
            runRepository.updateError(runId, errorCode.code(),
                    message == null ? errorCode.defaultMessage() : message);
        }
    }
}
