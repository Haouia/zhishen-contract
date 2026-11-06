package com.contractreview.agent;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.IdempotencyService;
import com.contractreview.persistence.RunRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 运行协调器（T2.5）。
 *
 * <p>{@code createRun} 同事务写 agent_run（QUEUED + 五要素 + request_sha256）+
 * 类型扩展表（review_task / question_task）+ idempotency_record(scope=CREATE_REVIEW|CREATE_QUESTION)；
 * 计数上限在 Java 用 {@code UPDATE ... WHERE model_rounds < 8} 受影响行数强制（DB CHECK 兜底）。</p>
 */
@Service
public class RunCoordinator {

    private final RunRepository runRepository;
    private final IdempotencyService idempotencyService;

    public RunCoordinator(RunRepository runRepository, IdempotencyService idempotencyService) {
        this.runRepository = runRepository;
        this.idempotencyService = idempotencyService;
    }

    /** 创建运行的输入（五要素 + 类型扩展字段 + 幂等键）。 */
    public record CreateRunRequest(
            String runType,                // REVIEW | QUESTION
            String mode,                   // OFFLINE | LIVE | BASELINE
            String contractVersionId,      // REVIEW 必填
            String knowledgeBaseVersionId, // 必填
            String reviewRuleVersionId,    // REVIEW 必填
            String modelProfileId,
            String modelIdentifier,
            LocalDate queryDate,
            String requestSha256,
            // review_task 扩展
            String partyName,
            String partyRole,
            String contentConfirmationId,
            String partyConfirmationId,
            // question_task 扩展
            String questionText,
            String scopeMode,
            String relatedRunId,
            List<String> questionContractVersionIds,    // 问答检索范围（≤10）
            List<String> questionContractSelectionKinds, // 与 versionIds 对齐的 CURRENT/HISTORY
            // 幂等
            String idempotencyKey
    ) {}

    /**
     * 创建运行（同事务）：幂等领取 → agent_run(QUEUED) → 类型扩展表。
     *
     * @return runId（幂等命中时返回旧 runId）
     */
    @Transactional
    public String createRun(CreateRunRequest req) {
        // M1-8：拒绝空/空白幂等键，避免命中数据库 NOT NULL 错误或静默复用
        if (req.idempotencyKey() == null || req.idempotencyKey().isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "idempotencyKey 必填");
        }
        String runId = UUID.randomUUID().toString();
        // scope 以 idempotency_record.scope ENUM 为准（SQL 权威源）
        String scope = "REVIEW".equals(req.runType()) ? "CREATE_REVIEW" : "CREATE_QUESTION";

        IdempotencyService.Claim claim = idempotencyService.claimOrCreate(
                scope, req.idempotencyKey(), req.requestSha256(), "agent_run", runId);
        if (claim.existed()) {
            return claim.resourceId(); // 同键同摘要：复用旧 runId
        }

        runRepository.insertRun(runId, req.runType(), req.mode(),
                req.contractVersionId(), req.knowledgeBaseVersionId(), req.reviewRuleVersionId(),
                req.modelProfileId(), req.modelIdentifier(), req.queryDate(),
                req.requestSha256());

        if ("REVIEW".equals(req.runType())) {
            runRepository.insertReviewTask(runId, req.partyName(), req.partyRole(),
                    req.contentConfirmationId(), req.partyConfirmationId());
        } else {
            runRepository.insertQuestionTask(runId, req.questionText(), req.scopeMode(), req.relatedRunId());
            List<String> versionIds = req.questionContractVersionIds() == null
                    ? List.of() : req.questionContractVersionIds();
            List<String> kinds = req.questionContractSelectionKinds() == null
                    ? List.of() : req.questionContractSelectionKinds();
            int n = Math.min(versionIds.size(), 10);
            for (int i = 0; i < n; i++) {
                String kind = i < kinds.size() ? kinds.get(i) : "CURRENT";
                runRepository.insertQuestionTaskContract(runId, versionIds.get(i), kind, i + 1);
            }
        }
        // 同事务收口幂等记录：此前 complete() 从未被调用，记录永远停在 IN_PROGRESS
        idempotencyService.complete(scope, req.idempotencyKey(), runId);
        return runId;
    }
}
