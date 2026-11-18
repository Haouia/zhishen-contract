package com.contractreview.service;

import com.contractreview.agent.RunDispatcher;
import com.contractreview.budget.BudgetService;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.Json;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.gateway.UncertainSendException;
import com.contractreview.model.ChatModelAdapter;
import com.contractreview.persistence.BudgetRepository;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.ExternalCallRepository.ExternalCall;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.util.HashSet;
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
 *   <li>CONFIRMED_DONE：有有效模型响应才补记 DONE 并结算、恢复；缺少响应只留痕，保持待核对；</li>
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
    private final ChatModelAdapter chatModelAdapter;
    private final TransactionTemplate tx;

    public ManualReviewService(ExternalCallRepository externalCallRepository,
            RunRepository runRepository, BudgetRepository budgetRepository,
            BudgetService budgetService, RunDispatcher runDispatcher,
            RequestFingerprint fingerprint, ChatModelAdapter chatModelAdapter,
            PlatformTransactionManager transactionManager) {
        this.externalCallRepository = externalCallRepository;
        this.runRepository = runRepository;
        this.budgetRepository = budgetRepository;
        this.budgetService = budgetService;
        this.runDispatcher = runDispatcher;
        this.fingerprint = fingerprint;
        this.chatModelAdapter = chatModelAdapter;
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
     * @param modelResponse 供应商原始模型响应（含 choices 和 usage）；缺失时保留待核对
     */
    public Map<String, Object> review(String runId, long callId, String operator,
            String vendorBasis, String requestSha256, String conclusion, Map<String, Object> modelResponse) {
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

        if (modelResponse != null && !"CONFIRMED_DONE".equals(conclusion)) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "仅确认完成时可回填模型响应");
        }
        Map<String, Object> response = modelResponse == null ? null : validateResponse(call, modelResponse);
        String reviewId = UUID.randomUUID().toString();
        boolean resume = Boolean.TRUE.equals(tx.execute(status ->
                apply(runId, call, reviewId, operator, vendorBasis, requestSha256, conclusion, response)));
        if (resume) {
            // 先落库后恢复图（从检查点继续，thread_id=runId 幂等）
            runDispatcher.rerun(runId);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reviewId", reviewId);
        result.put("conclusion", conclusion);
        result.put("callId", callId);
        result.put("responseRequired", "CONFIRMED_DONE".equals(conclusion) && response == null);
        result.put("runStatus", runRepository.findRunHeader(runId)
                .map(RunHeader::status).orElse(null));
        return result;
    }

    private Map<String, Object> validateResponse(ExternalCall call, Map<String, Object> raw) {
        // shortcut: 仅回填模型响应；补查需接入对应响应验证器后才可恢复，缺失时保持待核对。
        if (!"MODEL".equals(call.callKind())) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "仅模型调用支持回填模型响应");
        }
        JsonNode node = Json.MAPPER.valueToTree(raw);
        JsonNode message = node.path("choices").path(0).path("message");
        JsonNode calls = message.path("tool_calls");
        if (!"assistant".equals(message.path("role").asText()) || !calls.isArray() || calls.isEmpty()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "模型响应须包含 assistant 消息和 tool_calls");
        }
        Set<String> ids = new HashSet<>();
        for (JsonNode item : calls) {
            JsonNode function = item.path("function");
            String id = item.path("id").asText("");
            if (!item.path("id").isString() || id.isBlank() || !ids.add(id)
                    || !"function".equals(item.path("type").asText()) || !function.path("name").isString()
                    || function.path("name").asText("").isBlank() || !function.path("arguments").isString()) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR, "模型响应的工具调用结构无效");
            }
            try {
                JsonNode args = Json.MAPPER.readTree(function.path("arguments").asText());
                if (args == null || !args.isObject()) {
                    throw new ConflictException(ErrorCode.VALIDATION_ERROR, "工具参数须为 JSON 对象");
                }
            } catch (JacksonException e) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR, "工具参数不是合法 JSON");
            }
        }
        try {
            return chatModelAdapter.normalizeResponse(node);
        } catch (UncertainSendException e) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, e.getMessage());
        }
    }

    /**
     * 单事务落库（写入 manual_call_review + external_call 状态 + 预算 + run 状态）。
     *
     * @return 是否需在提交后恢复图（CONFIRMED_DONE 且无其余未决调用）
     */
    private boolean apply(String runId, ExternalCall call, String reviewId, String operator,
            String vendorBasis, String requestSha256, String conclusion, Map<String, Object> response) {
        Long reservedMicro = budgetRepository.findReservedMicro(call.id());
        boolean budgetReserveReleased = false;

        switch (conclusion) {
            case "CONFIRMED_DONE" -> {
                if (response == null) {
                    externalCallRepository.insertManualReview(reviewId, call.id(), operator, vendorBasis,
                            requestSha256, conclusion, false, "确认完成但缺少有效响应，保持待核对及预算预留");
                    return false;
                }
                String payload = fingerprint.canonicalize(response);
                Map<?, ?> usage = (Map<?, ?>) response.get("usage");
                Long costMicro = usage.get("cost_micro") instanceof Number n ? n.longValue() : null;
                if (externalCallRepository.confirmDone(call.id(), payload, fingerprint.sha256Hex(payload),
                        fingerprint.canonicalize(usage), costMicro) == 0) {
                    throw new ConflictException(ErrorCode.CONFLICT, "调用已被处理，请刷新后核对");
                }
                if (reservedMicro != null) {
                    budgetService.settle(runId, call.id(), reservedMicro, costMicro);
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
                "CONFIRMED_DONE".equals(conclusion) ? "确认已完成，补记实际模型响应" : null);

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
