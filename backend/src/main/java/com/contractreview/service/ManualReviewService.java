package com.contractreview.service;

import com.contractreview.agent.RunDispatcher;
import com.contractreview.budget.BudgetService;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.persistence.BudgetRepository;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.ExternalCallRepository.ExternalCall;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 外部调用人工核对闭环（阶段⑤ T5.3）。
 *
 * <p>发送结果不明（UNCERTAIN）的调用进入 PENDING 后禁止自动重发；人工核对写
 * {@code manual_call_review}，按结论推进（单事务落库，提交后才恢复图）：</p>
 * <ul>
 *   <li>CONFIRMED_DONE：补记响应占位 → external_call DONE + 结算预留，其余无未决调用时
 *       PENDING→RUNNING 从检查点继续；</li>
 *   <li>CONFIRMED_NOT_SENT：external_call FAILED + 释放预留，其余无未决调用时 PENDING→FAILED；</li>
 *   <li>INCONCLUSIVE：仅留痕，保持 PENDING（不明确时保持待处理）。</li>
 * </ul>
 */
@Service
public class ManualReviewService {

    private static final Set<String> CONCLUSIONS =
            Set.of("CONFIRMED_DONE", "CONFIRMED_NOT_SENT", "INCONCLUSIVE");

    private final ExternalCallRepository externalCallRepository;
    private final RunRepository runRepository;
    private final BudgetRepository budgetRepository;
    private final BudgetService budgetService;
    private final RunDispatcher runDispatcher;
    private final RequestFingerprint fingerprint;
    private final TransactionTemplate tx;

    public ManualReviewService(ExternalCallRepository externalCallRepository,
            RunRepository runRepository, BudgetRepository budgetRepository,
            BudgetService budgetService, RunDispatcher runDispatcher,
            RequestFingerprint fingerprint, PlatformTransactionManager transactionManager) {
        this.externalCallRepository = externalCallRepository;
        this.runRepository = runRepository;
        this.budgetRepository = budgetRepository;
        this.budgetService = budgetService;
        this.runDispatcher = runDispatcher;
        this.fingerprint = fingerprint;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * 提交一次人工核对。
     *
     * @param runId        运行 id（须处于 PENDING）
     * @param callId       外部调用 id（须 UNCERTAIN 且归属该运行）
     * @param operator     操作人（必填）
     * @param vendorBasis  供应商依据（必填）
     * @param requestSha256 原请求指纹（须与调用记录的 request_sha256 一致）
     * @param conclusion   CONFIRMED_DONE / CONFIRMED_NOT_SENT / INCONCLUSIVE
     */
    public Map<String, Object> review(String runId, long callId, String operator,
            String vendorBasis, String requestSha256, String conclusion) {
        if (conclusion == null || !CONCLUSIONS.contains(conclusion)) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "conclusion 必须是 CONFIRMED_DONE / CONFIRMED_NOT_SENT / INCONCLUSIVE");
        }
        if (operator == null || operator.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "operator 不能为空");
        }
        if (vendorBasis == null || vendorBasis.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "vendorBasis 不能为空");
        }

        RunHeader run = runRepository.findRunHeader(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));
        if (!"PENDING".equals(run.status())) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "仅 PENDING 状态的运行可人工核对，当前：" + run.status());
        }
        ExternalCall call = externalCallRepository.findById(callId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "调用不存在：" + callId));
        if (!runId.equals(call.runId())) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "调用不属于该运行");
        }
        if (!"UNCERTAIN".equals(call.sendState())) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "仅 UNCERTAIN 状态的调用可人工核对，当前：" + call.sendState());
        }
        if (requestSha256 == null || !requestSha256.equals(call.requestSha256())) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "request_sha256 与原请求指纹不一致");
        }

        String reviewId = UUID.randomUUID().toString();
        boolean resume = Boolean.TRUE.equals(tx.execute(status ->
                apply(runId, call, reviewId, operator, vendorBasis, requestSha256, conclusion)));
        if (resume) {
            // 先落库后恢复图（从检查点继续，thread_id=runId 幂等）
            runDispatcher.rerun(runId);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reviewId", reviewId);
        result.put("conclusion", conclusion);
        result.put("callId", callId);
        result.put("runStatus", runRepository.findRunHeader(runId)
                .map(RunHeader::status).orElse(null));
        return result;
    }

    /**
     * 单事务落库（写入 manual_call_review + external_call 状态 + 预算 + run 状态）。
     *
     * @return 是否需在提交后恢复图（CONFIRMED_DONE 且无其余未决调用）
     */
    private boolean apply(String runId, ExternalCall call, String reviewId, String operator,
            String vendorBasis, String requestSha256, String conclusion) {
        Long reservedMicro = budgetRepository.findReservedMicro(call.id());
        boolean budgetReserveReleased = false;

        switch (conclusion) {
            case "CONFIRMED_DONE" -> {
                // 补记响应占位（满足 chk_ec_done），结算预留（实际费用未知，单独计未知费用）
                String payload = fingerprint.canonicalize(Map.of(
                        "manuallyConfirmedDone", true,
                        "operator", operator,
                        "vendorBasis", vendorBasis));
                if (externalCallRepository.confirmDone(call.id(), payload, fingerprint.sha256Hex(payload)) == 0) {
                    throw new ConflictException(ErrorCode.CONFLICT, "调用已被处理，请刷新后核对");
                }
                if (reservedMicro != null) {
                    budgetService.settle(runId, call.id(), reservedMicro, null);
                    budgetReserveReleased = true;
                }
            }
            case "CONFIRMED_NOT_SENT" -> {
                if (externalCallRepository.confirmFailed(call.id(), ErrorCode.UNCERTAIN_CALL.code(),
                        "人工核对确认未发送：" + vendorBasis) == 0) {
                    throw new ConflictException(ErrorCode.CONFLICT, "调用已被处理，请刷新后核对");
                }
                if (reservedMicro != null) {
                    budgetService.release(runId, call.id(), reservedMicro);
                    budgetReserveReleased = true;
                }
            }
            case "INCONCLUSIVE" -> { /* 仅留痕，保持 UNCERTAIN + PENDING */ }
            default -> throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "非法 conclusion：" + conclusion);
        }

        externalCallRepository.insertManualReview(reviewId, call.id(), operator, vendorBasis,
                requestSha256, conclusion, budgetReserveReleased,
                "CONFIRMED_DONE".equals(conclusion) ? "确认已发送完成，补记响应" : null);

        // 无其余未决调用时才推进 run；否则保持 PENDING，待其余调用逐一核对
        boolean pendingLeft = externalCallRepository.hasPendingCalls(runId);
        if (pendingLeft) {
            return false;
        }
        if ("CONFIRMED_DONE".equals(conclusion)) {
            transition(runId, "PENDING", "RUNNING", "人工核对确认已发送完成，从检查点继续");
            return true;
        }
        if ("CONFIRMED_NOT_SENT".equals(conclusion)) {
            transition(runId, "PENDING", "FAILED", "人工核对确认未发送，释放预留");
        }
        return false;
    }

    /** PENDING → to 乐观锁迁移 + 状态历史（非法迁移/并发变化由受影响行数拒绝）。 */
    private void transition(String runId, String from, String to, String reason) {
        int updated = runRepository.updateStatus(runId, from, to);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.CONFLICT, "运行状态已变化，无法推进：" + runId);
        }
        runRepository.insertStatusHistory(runId, from, to, reason);
    }
}
