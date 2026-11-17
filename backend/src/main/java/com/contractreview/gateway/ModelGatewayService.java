package com.contractreview.gateway;

import com.contractreview.agent.AgentStateMachine;
import com.contractreview.common.Json;
import com.contractreview.budget.BudgetService;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.model.ChatModelAdapter;
import com.contractreview.model.OfflineDummyResponder;
import com.contractreview.model.SampleBindingService;
import com.contractreview.persistence.ConfigRepository;
import com.contractreview.persistence.ConfigRepository.ModelProfile;
import com.contractreview.persistence.ContractRepository;
import com.contractreview.persistence.ContractRepository.ContractVersion;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 模型网关（T2.6）。
 *
 * <p>单次调用（禁用自动重试）：{@code claim(runId, stepNo, 请求)} 查 external_call 唯一键 +
 * 请求指纹 SHA-256——DONE 同指纹复用已存响应、同键异指纹 409 不覆盖、SENDING/UNCERTAIN 拒绝
 * 自动重发；RESERVED（预算预留）→ SENDING → 分派（离线替身/真实模型）→
 * DONE/FAILED（释放预留）/UNCERTAIN（保持预留，run 转 PENDING）。</p>
 *
 * <p>事务边界（三阶段，避免网络调用持有行锁）：① 事务内 claim→insertReserved→reserve→markSending；
 * ② 无事务分派（离线替身纯内存/真实模型网络）；③ 事务内 markDone+settle / markFailed+release /
 * markUncertain+run→PENDING。每段独立提交，异常不回滚已提交的发送状态。</p>
 *
 * <p>离线替身（OfflineDummyResponder）放本网关之后：三模式复用 + 服务端绑定才可信。
 * 真实模型默认禁用（MODEL_DISABLED），阶段⑥启用。</p>
 */
@Service
public class ModelGatewayService {

    private static final Logger log = LoggerFactory.getLogger(ModelGatewayService.class);

    private final ExternalCallService externalCallService;
    private final ExternalCallRepository externalCallRepository;
    private final BudgetService budgetService;
    private final RunRepository runRepository;
    private final ConfigRepository configRepository;
    private final ContractRepository contractRepository;
    private final SampleBindingService sampleBindingService;
    private final OfflineDummyResponder offlineDummyResponder;
    private final ChatModelAdapter chatModelAdapter;
    private final RequestFingerprint fingerprint;
    private final AgentStateMachine stateMachine;

    private final TransactionTemplate tx;
    private final JsonMapper mapper = Json.MAPPER;

    private record Reservation(long callId, long amountMicro) {}

    public ModelGatewayService(ExternalCallService externalCallService,
            ExternalCallRepository externalCallRepository, BudgetService budgetService,
            RunRepository runRepository, ConfigRepository configRepository,
            ContractRepository contractRepository, SampleBindingService sampleBindingService,
            OfflineDummyResponder offlineDummyResponder, ChatModelAdapter chatModelAdapter,
            RequestFingerprint fingerprint, AgentStateMachine stateMachine,
            PlatformTransactionManager transactionManager) {
        this.externalCallService = externalCallService;
        this.externalCallRepository = externalCallRepository;
        this.budgetService = budgetService;
        this.runRepository = runRepository;
        this.configRepository = configRepository;
        this.contractRepository = contractRepository;
        this.sampleBindingService = sampleBindingService;
        this.offlineDummyResponder = offlineDummyResponder;
        this.chatModelAdapter = chatModelAdapter;
        this.fingerprint = fingerprint;
        this.stateMachine = stateMachine;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * 模型单次调用（契约 F1 {@code POST /internal/gateway/model/call}）。
     *
     * @return {@code {message, usage, model}}
     */
    public Map<String, Object> call(String runId, int stepNo,
            List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        RunHeader run = runRepository.findRunHeader(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));
        rejectIfTerminal(run);

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("runId", runId);
        request.put("stepNo", stepNo);
        request.put("messages", messages);
        request.put("tools", tools);
        String requestSha256 = fingerprint.fingerprint(request);

        Map<String, Object> reused = reuseIfDone(runId, stepNo, requestSha256);
        if (reused != null) {
            return reused;
        }

        ModelProfile profile = configRepository.findModelById(run.modelProfileId())
                .orElseThrow(() -> new ConflictException(ErrorCode.MODEL_DISABLED, "模型配置不存在"));
        boolean offline = "OFFLINE_DUMMY".equals(profile.mode());
        boolean question = "QUESTION".equals(run.runType());
        JsonNode report = offline ? offlineFixture(run, question) : null;

        Long maximumCost = offline ? Long.valueOf(0) : chatModelAdapter.maximumCostMicro();
        Reservation reservation = reserveCall(runId, stepNo, profile, request, requestSha256, maximumCost);
        Map<String, Object> response = dispatchOrFail(runId, reservation, offline, question, profile,
                stepNo, messages, tools, report);
        completeCall(runId, reservation, response);
        return response;
    }

    /**
     * 终态运行（COMPLETED/FAILED）拒绝再写入：防止 Java 侧超时判 FAILED 后，
     * 仍存活的后台 Python 图继续 reserveCall/markDone/settle，为终态运行记账。
     */
    private void rejectIfTerminal(RunHeader run) {
        if ("COMPLETED".equals(run.status()) || "FAILED".equals(run.status())) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "运行已终态（" + run.status() + "），拒绝模型调用");
        }
    }

    /**
     * 去重：DONE 复用 / 异指纹冲突 / 发送状态未决禁止自动重发。
     *
     * @return 已存响应；{@code null} 表示新建调用
     */
    private Map<String, Object> reuseIfDone(String runId, int stepNo, String requestSha256) {
        ExternalCallService.ClaimResult claim = externalCallService.claim(runId, stepNo, requestSha256);
        return switch (claim.outcome()) {
            case REUSE -> parseResponse(claim.call().responsePayload());
            case CONFLICT -> throw new ConflictException(ErrorCode.CALL_CONFLICT,
                    "同步骤号但请求指纹不一致，拒绝复用：" + runId + "/" + stepNo);
            case BLOCKED_SENDING, BLOCKED_UNCERTAIN, BLOCKED_RESERVED ->
                    throw new ConflictException(ErrorCode.UNCERTAIN_CALL, "调用发送状态未决，禁止自动重发");
            case BLOCKED_FAILED -> throw new ConflictException(ErrorCode.INTERNAL_ERROR,
                    "该步骤调用已失败：" + claim.call().errorCode());
            case NEW -> null;
        };
    }

    /** 离线替身服务端绑定：审查按合同版本 content_sha256，问答按问题+KB+合同范围（M1-1）。 */
    private JsonNode offlineFixture(RunHeader run, boolean question) {
        return question ? offlineAnswer(run) : offlineReport(run);
    }

    /** 离线审查绑定（FR-EXT-013）：合同版本 content_sha256 必须命中绑定。 */
    private JsonNode offlineReport(RunHeader run) {
        String contentSha = contractRepository.findVersionById(run.contractVersionId())
                .map(ContractVersion::textSha256)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "合同版本不存在"));
        return sampleBindingService.reportFor(contentSha)
                .orElseThrow(() -> new ConflictException(ErrorCode.SAMPLE_NOT_BOUND,
                        "非绑定样本，OFFLINE 审查被拒"));
    }

    /** 离线问答绑定（M1-1）：问题摘要 + KB 版本 + 合同版本范围命中绑定，不得复用审查报告。 */
    private JsonNode offlineAnswer(RunHeader run) {
        RunRepository.QuestionTask question = runRepository.findQuestionTask(run.id())
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "问答任务不存在"));
        List<String> versionIds = runRepository.findQuestionContractVersionIds(run.id());
        Optional<JsonNode> answer = sampleBindingService.answerFor(question.questionText(),
                run.knowledgeBaseVersionId(), versionIds);
        // 固定版本 ID 绑定未命中时，尝试内容摘要绑定：同一内容经 UI 重新导入后
        // 版本 ID 随机变化，但内容摘要不变（仅单版本检索范围，避免多合同歧义）。
        if (answer.isEmpty() && versionIds.size() == 1) {
            answer = contractRepository.findVersionById(versionIds.get(0))
                    .flatMap(v -> sampleBindingService.answerForContentSha(question.questionText(),
                            v.textSha256()));
        }
        return answer.orElseThrow(() -> new ConflictException(ErrorCode.SAMPLE_NOT_BOUND,
                "非绑定问答样本，OFFLINE 问答被拒"));
    }

    /** ① 事务：RESERVED → 预算预留 → SENDING（离线替身免费，金额 0、费用已知）。 */
    private Reservation reserveCall(String runId, int stepNo, ModelProfile profile,
            Map<String, Object> request, String requestSha256, Long maximumCost) {
        return tx.execute(status -> {
            // 计数上限：模型轮次 <8 用受影响行数强制（DB CHECK 兜底），超限未发送任何请求
            if (!runRepository.tryIncrementModelRounds(runId)) {
                throw new ConflictException(ErrorCode.LIMIT_EXCEEDED, "模型轮次达到上限");
            }
            long id = externalCallRepository.insertReserved(runId, stepNo, "MODEL",
                    profile.provider(), requestSha256, fingerprint.canonicalize(request));
            long amountMicro = budgetService.reserve(runId, id, maximumCost);
            externalCallRepository.markSending(id);
            return new Reservation(id, amountMicro);
        });
    }

    /** ② 无事务分派（离线替身内存 / 真实模型禁自动重试）；异常时按语义落库并退费。 */
    private Map<String, Object> dispatchOrFail(String runId, Reservation reservation, boolean offline,
            boolean question, ModelProfile profile, int stepNo, List<Map<String, Object>> messages,
            List<Map<String, Object>> tools, JsonNode report) {
        try {
            return dispatch(offline, question, profile, stepNo, messages, tools, report);
        } catch (UncertainSendException e) {
            // ③ 事务：保持预留 + run 转 PENDING 待人工核对
            tx.executeWithoutResult(status -> {
                if (externalCallRepository.markUncertain(reservation.callId(),
                        ErrorCode.UNCERTAIN_CALL.code(), e.getMessage()) == 0) {
                    return;
                }
                // 乐观锁：状态已被并发修改（如恢复服务已转 PENDING/FAILED）时放弃迁移，
                // 不覆盖他人结果；external_call 的 UNCERTAIN 记录保留，供人工核对。
                boolean moved = stateMachine.transition(runId, AgentStateMachine.RunStatus.RUNNING,
                        AgentStateMachine.RunStatus.PENDING, "外部调用发送结果不明，需人工核对");
                if (!moved) {
                    log.warn("run {} 外部调用不确定，但状态已被并发修改，放弃 RUNNING→PENDING", runId);
                }
            });
            throw new ConflictException(ErrorCode.UNCERTAIN_CALL, e.getMessage());
        } catch (ConflictException e) {
            // ③ 事务：失败 → 释放预留 + 退模型轮次（明确失败未产生费用）
            failCall(runId, reservation, e.errorCode().code(), e.getMessage());
            throw e;
        } catch (RuntimeException e) {
            // ③ 事务：失败 → 释放预留 + 退模型轮次
            failCall(runId, reservation, ErrorCode.INTERNAL_ERROR.code(), e.getMessage());
            throw e;
        }
    }

    /** ③ 事务：失败落库、释放预算预留并退回模型轮次。 */
    private void failCall(String runId, Reservation reservation, String code, String message) {
        tx.executeWithoutResult(status -> {
            if (externalCallRepository.markFailed(reservation.callId(), code, message) == 1) {
                budgetService.release(runId, reservation.callId(), reservation.amountMicro());
                runRepository.decrementModelRounds(runId);
            }
        });
    }

    /** ③ 事务：DONE → 结算（离线替身费用 0；真实模型按用量×单价计费，未知则显式 NULL）。 */
    private void completeCall(String runId, Reservation reservation, Map<String, Object> response) {
        String payload = fingerprint.canonicalize(response);
        Map<String, Object> usage = usageOf(response);
        Long costMicro = costMicroOf(usage);
        boolean costKnown = costKnownOf(usage);
        tx.executeWithoutResult(status -> {
            if (externalCallRepository.markDone(reservation.callId(), payload, fingerprint.sha256Hex(payload),
                    fingerprint.canonicalize(usage), null, costMicro, "CNY", costKnown, null, null) == 0) {
                throw new ConflictException(ErrorCode.UNCERTAIN_CALL, "调用状态已变化，请核对运行审计");
            }
            budgetService.settle(runId, reservation.callId(), reservation.amountMicro(), costMicro);
        });
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> usageOf(Map<String, Object> response) {
        Object usage = response == null ? null : response.get("usage");
        return usage instanceof Map ? (Map<String, Object>) usage : Map.of();
    }

    private Long costMicroOf(Map<String, Object> usage) {
        Object cost = usage.get("cost_micro");
        if (cost instanceof Number n) {
            return n.longValue();
        }
        // 离线替身：无 usage → 费用 0（已知免费）；真实模型 cost_known=false 时
        // usage 非空但缺 cost_micro → 返回 null（未知费用），由 settle 走 unknown 分支而非写 0。
        return usage.isEmpty() ? 0L : null;
    }

    private boolean costKnownOf(Map<String, Object> usage) {
        Object known = usage.get("cost_known");
        if (known instanceof Boolean b) {
            return b;
        }
        // 离线替身：无 usage → 费用已知（0）
        return true;
    }

    private Map<String, Object> dispatch(boolean offline, boolean question, ModelProfile profile,
            int stepNo, List<Map<String, Object>> messages, List<Map<String, Object>> tools,
            JsonNode report) {
        boolean hasTools = tools != null && !tools.isEmpty();
        if (offline) {
            return question
                    ? offlineDummyResponder.respondQuestion(stepNo, messages, report, hasTools)
                    : offlineDummyResponder.respond(stepNo, messages, report, hasTools);
        }
        return chatModelAdapter.call(profile, messages, tools);
    }

    private Map<String, Object> parseResponse(String payload) {
        try {
            return mapper.readValue(payload, new TypeReference<>() {});
        } catch (JacksonException e) {
            throw new ConflictException(ErrorCode.INTERNAL_ERROR, "已存响应反序列化失败");
        }
    }
}
