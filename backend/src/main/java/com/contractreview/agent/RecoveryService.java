package com.contractreview.agent;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.persistence.DecisionRepository;
import com.contractreview.persistence.DecisionRepository.Decision;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.ResultRepository;
import com.contractreview.persistence.ResultRepository.Revision;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.AgentResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 重启恢复服务（T2.7 骨架）。
 *
 * <p>触发：{@code ApplicationReadyEvent} + {@code POST /api/runs/{id}/recover}。
 * 四场景：QUEUED 重回队列；AWAITING_APPROVAL 不动（数据全在 MySQL）；
 * RUNNING 逐 external_call 核查（SENDING/UNCERTAIN → 保守转 PENDING），有检查点则
 * agent/start 恢复（thread_id），无检查点 FAILED(RECOVERY_NO_CHECKPOINT) 绝不盲重放；
 * COMPLETED 但 Python 仍 interrupt → agent/resume 排空（幂等）。</p>
 */
@Service
public class RecoveryService {

    private static final Logger log = LoggerFactory.getLogger(RecoveryService.class);

    private final RunRepository runRepository;
    private final ExternalCallRepository externalCallRepository;
    private final RunDispatcher runDispatcher;
    private final AgentStateMachine stateMachine;
    private final PythonClient pythonClient;
    private final DecisionRepository decisionRepository;
    private final ResultRepository resultRepository;

    public RecoveryService(RunRepository runRepository, ExternalCallRepository externalCallRepository,
            RunDispatcher runDispatcher, AgentStateMachine stateMachine, PythonClient pythonClient,
            DecisionRepository decisionRepository, ResultRepository resultRepository) {
        this.runRepository = runRepository;
        this.externalCallRepository = externalCallRepository;
        this.runDispatcher = runDispatcher;
        this.stateMachine = stateMachine;
        this.pythonClient = pythonClient;
        this.decisionRepository = decisionRepository;
        this.resultRepository = resultRepository;
    }

    /** 启动时恢复：QUEUED 重回队列 + RUNNING/COMPLETED 逐条核查。 */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverAllOnStartup() {
        var interrupted = runRepository.findRunIdsByStatus("RUNNING");
        runDispatcher.promoteQueued(); // QUEUED 重回队列
        for (String runId : interrupted) {
            recover(runId);
        }
        for (String runId : runRepository.findRunIdsByStatus("COMPLETED")) {
            recover(runId);
        }
        // AWAITING_APPROVAL / PENDING 不自动处理：前者数据全在 MySQL，后者待人工核对
    }

    /** 手动恢复单个运行（幂等；终态/人工等待态按场景处理）。 */
    public void recover(String runId) {
        RunHeader run = runRepository.findRunHeader(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));
        switch (run.status()) {
            case "QUEUED" -> runDispatcher.promoteQueued();
            case "AWAITING_APPROVAL" -> { /* 数据全在 MySQL，不动 */ }
            case "PENDING" -> { /* 发送结果不明，待人工核对，不自动重发 */ }
            case "RUNNING" -> recoverRunning(runId);
            case "COMPLETED" -> recoverCompleted(runId);
            default -> { /* FAILED 终态，不动 */ }
        }
    }

    private void recoverRunning(String runId) {
        // SENDING 是崩溃窗口遗留（标记发送后、记录结果前），结果不明：先统一标 UNCERTAIN，
        // 再连同 UNCERTAIN 一起保守转 PENDING（保持预留，禁止自动重发），
        // 保证 ManualReviewService 有人工出口（只收 UNCERTAIN 调用）。
        externalCallRepository.markSendingAsUncertainByRun(runId,
                ErrorCode.UNCERTAIN_CALL.code(), "重启恢复：发送中调用结果不明");
        if (externalCallRepository.hasPendingCalls(runId)) {
            boolean moved = stateMachine.transition(runId, AgentStateMachine.RunStatus.RUNNING,
                    AgentStateMachine.RunStatus.PENDING, "存在发送结果不明调用，保守转待人工核对");
            if (moved) {
                log.warn("run {} 存在未决外部调用，已保守转 PENDING", runId);
            }
            return;
        }
        // 有检查点则恢复 LangGraph（thread_id=runId 幂等）；无检查点绝不盲重放
        if (runRepository.findCheckpointRef(runId).isPresent()) {
            if (runDispatcher.rerun(runId)) {
                log.info("run {} 有检查点，已重新入槽恢复执行", runId);
            } else {
                log.warn("run {} 有检查点但执行槽已满，保持 RUNNING 待下次恢复", runId);
            }
        } else {
            // 乐观锁：仅当本次迁移成功才写错误字段，避免污染被并发侧改成其他状态的 run。
            boolean moved = stateMachine.transition(runId, AgentStateMachine.RunStatus.RUNNING,
                    AgentStateMachine.RunStatus.FAILED, "无检查点，禁止盲重放");
            if (moved) {
                runRepository.updateError(runId, ErrorCode.RECOVERY_NO_CHECKPOINT.code(),
                        ErrorCode.RECOVERY_NO_CHECKPOINT.defaultMessage());
                log.warn("run {} 无检查点，已转 FAILED(RECOVERY_NO_CHECKPOINT)", runId);
            } else {
                log.warn("run {} 无检查点，但状态已被并发修改，放弃转 FAILED", runId);
            }
        }
    }

    private void recoverCompleted(String runId) {
        // COMPLETED 但 Python 仍处 interrupt → agent/resume 排空（幂等）。
        // accepted 取自已落库决定的 ACCEPTED 候选（集合与落库时一致，resume 命中幂等返回版本）。
        Decision decision = decisionRepository.findDecisionByRunId(runId).orElse(null);
        if (decision == null) {
            return; // 无决定（不应发生），无需排空
        }
        Map<String, String> idToCandidate = resultRepository.findRevisionsByRunId(runId).stream()
                .collect(Collectors.toMap(Revision::id, Revision::candidateId));
        var accepted = decisionRepository.findItemsByDecisionId(decision.id()).stream()
                .filter(it -> "ACCEPTED".equals(it.decision()))
                .map(it -> idToCandidate.get(it.revisionId()))
                .filter(Objects::nonNull)
                .sorted()
                .toList();
        try {
            AgentResult result = pythonClient.agentResume(runId, accepted);
            log.info("run {} COMPLETED interrupt 排空结果：{}",
                    runId, result == null ? "null" : result.status());
        } catch (Exception e) {
            // 降级设计：业务结果已落库，图状态排空失败不改变事实（幂等，下次恢复再试）
            log.warn("run {} COMPLETED 排空失败（幂等，下次恢复再试）：{}", runId, e.getMessage());
        }
    }
}
