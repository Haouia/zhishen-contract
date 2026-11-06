package com.contractreview.gateway;

import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.ExternalCallRepository.ExternalCall;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 外部调用服务（T2.6/T2.7）。
 *
 * <p>统一记录模型/MCP/网页调用的 external_call：唯一键、请求指纹、发送状态、
 * 响应摘要、复用关系、费用；DONE 同指纹复用（记复用事件）、同键异指纹 409。</p>
 *
 * <p>claim 去重语义（EXR-004）：{@code (run_id, step_no)} 唯一；DONE 同指纹复用已存
 * 响应、同键异指纹冲突不覆盖；SENDING/UNCERTAIN 一律拒绝自动重发。</p>
 */
@Service
public class ExternalCallService {

    /** claim 结果：新建 / 复用 / 冲突 / 各类阻塞。 */
    public enum ClaimOutcome { NEW, REUSE, CONFLICT, BLOCKED_SENDING, BLOCKED_UNCERTAIN, BLOCKED_RESERVED, BLOCKED_FAILED }

    public record ClaimResult(ClaimOutcome outcome, ExternalCall call) {
        static ClaimResult of(ClaimOutcome outcome) {
            return new ClaimResult(outcome, null);
        }

        static ClaimResult of(ClaimOutcome outcome, ExternalCall call) {
            return new ClaimResult(outcome, call);
        }
    }

    private final ExternalCallRepository externalCallRepository;

    public ExternalCallService(ExternalCallRepository externalCallRepository) {
        this.externalCallRepository = externalCallRepository;
    }

    /**
     * 按唯一键领取调用。
     *
     * @param runId         运行 id
     * @param stepNo        步骤号（模型调用轮次）
     * @param requestSha256 请求规范化指纹
     * @return claim 结果（NEW 表示可插入 RESERVED；REUSE 表示直接复用已存响应）
     */
    public ClaimResult claim(String runId, int stepNo, String requestSha256) {
        Optional<ExternalCall> existing = externalCallRepository.findByRunAndStep(runId, stepNo);
        if (existing.isEmpty()) {
            return ClaimResult.of(ClaimOutcome.NEW);
        }
        ExternalCall call = existing.get();
        return switch (call.sendState()) {
            case "DONE" -> call.requestSha256().equals(requestSha256)
                    ? ClaimResult.of(ClaimOutcome.REUSE, call)
                    : ClaimResult.of(ClaimOutcome.CONFLICT, call);
            case "SENDING" -> ClaimResult.of(ClaimOutcome.BLOCKED_SENDING, call);
            case "UNCERTAIN" -> ClaimResult.of(ClaimOutcome.BLOCKED_UNCERTAIN, call);
            case "RESERVED" -> ClaimResult.of(ClaimOutcome.BLOCKED_RESERVED, call);
            case "FAILED" -> ClaimResult.of(ClaimOutcome.BLOCKED_FAILED, call);
            default -> ClaimResult.of(ClaimOutcome.CONFLICT, call);
        };
    }
}
