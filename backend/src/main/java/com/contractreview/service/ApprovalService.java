package com.contractreview.service;

import com.contractreview.agent.AgentStateMachine;
import com.contractreview.agent.RunDispatcher;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.IdempotencyService;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.persistence.ContractRepository;
import com.contractreview.persistence.ContractRepository.Confirmation;
import com.contractreview.persistence.ContractRepository.ContractBlock;
import com.contractreview.persistence.ContractRepository.ContractVersion;
import com.contractreview.persistence.DecisionRepository;
import com.contractreview.persistence.DecisionRepository.Decision;
import com.contractreview.persistence.ResultRepository;
import com.contractreview.persistence.ResultRepository.Revision;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import com.contractreview.python.PythonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 人工确认与修改决定服务（T2.8 / T4.3）。
 *
 * <p>{@link #confirm} 处理合同版本 CONTENT/PARTY 两条确认（追加写、幂等、不预选角色）。
 * {@link #applyDecision} 处理修改决定闭环：候选有效性复核 → 冲突校验 → 逐条决定落库 →
 * 按块序应用生成直接子版本 → 运行 AWAITING_APPROVAL→COMPLETED，全程单事务 + 幂等。</p>
 *
 * <p>落库顺序遵守「先落库后恢复图」关键决策：本方法不调用 Python agent，事务提交成功后
 * 由调用方决定是否 resume 图（阶段④ T4.3 仅需落库与状态闭环）。</p>
 */
@Service
public class ApprovalService {

    private static final Set<String> TYPES = Set.of("CONTENT", "PARTY");
    private static final Set<String> ROLES =
            Set.of("SERVICE_PROVIDER", "SERVICE_CLIENT", "OTHER");

    /** 修改决定生成的子版本归一化/解析器版本（与 ImportService 对齐）。 */
    private static final String NORMALIZATION_VERSION = "v1";
    private static final String DECISION_PARSER = "review-decision";

    /** 候选失效原因（落 review_revision.invalidated_reason）。 */
    private static final String INVALIDATION_REASON = "锚点原文或版本摘要已变化";

    private final ContractRepository contractRepository;
    private final ResultRepository resultRepository;
    private final DecisionRepository decisionRepository;
    private final RunRepository runRepository;
    private final ConflictResolver conflictResolver;
    private final IdempotencyService idempotencyService;
    private final RequestFingerprint fingerprint;
    private final RunDispatcher runDispatcher;
    private final PythonClient pythonClient;
    private final AgentStateMachine stateMachine;
    private final TransactionTemplate tx;
    private final TransactionTemplate newTx;

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    public ApprovalService(ContractRepository contractRepository, ResultRepository resultRepository,
            DecisionRepository decisionRepository, RunRepository runRepository,
            ConflictResolver conflictResolver, IdempotencyService idempotencyService,
            RequestFingerprint fingerprint, RunDispatcher runDispatcher, PythonClient pythonClient,
            AgentStateMachine stateMachine, PlatformTransactionManager transactionManager) {
        this.contractRepository = contractRepository;
        this.resultRepository = resultRepository;
        this.decisionRepository = decisionRepository;
        this.runRepository = runRepository;
        this.conflictResolver = conflictResolver;
        this.idempotencyService = idempotencyService;
        this.fingerprint = fingerprint;
        this.runDispatcher = runDispatcher;
        this.pythonClient = pythonClient;
        this.stateMachine = stateMachine;
        this.tx = new TransactionTemplate(transactionManager);
        // M1-5：失效候选须在独立事务持久化——本事务随后抛冲突回滚，同事务写入会一并丢失
        this.newTx = new TransactionTemplate(transactionManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 提交版本确认（CONTENT/PARTY，幂等）。 */
    public Map<String, Object> confirm(String versionId, String type, String partyName,
            String partyRole, String partyRoleNote, String confirmedBy, String note) {
        if (!TYPES.contains(type)) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "确认类型必须是 CONTENT 或 PARTY");
        }
        contractRepository.findVersionDetailById(versionId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "版本不存在：" + versionId));

        boolean isParty = "PARTY".equals(type);
        if (isParty) {
            if (partyName == null || partyName.isBlank() || partyRole == null) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR, "PARTY 确认必须提供主体名称与角色");
            }
            if (!ROLES.contains(partyRole)) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR, "非法主体角色：" + partyRole);
            }
        } else if (partyName != null || partyRole != null) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "CONTENT 确认不得携带主体名称或角色");
        }
        if (confirmedBy == null || confirmedBy.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "确认人不能为空");
        }

        Optional<Confirmation> existing = contractRepository.findConfirmation(versionId, type);
        if (existing.isPresent()) {
            Confirmation c = existing.get();
            // M1-8：同版本同类型但载荷不同 → 409，不静默复用旧记录
            if (!sameConfirmationPayload(c, partyName, partyRole, partyRoleNote, note)) {
                throw new ConflictException(ErrorCode.CONFLICT, "同版本同类型已存在不同确认载荷");
            }
            return toMap(c); // 幂等：同版本同类型同载荷返回已有
        }
        String id = UUID.randomUUID().toString();
        contractRepository.insertConfirmation(id, versionId, type,
                isParty ? partyName : null, isParty ? partyRole : null,
                isParty ? partyRoleNote : null, confirmedBy, note);
        return toMap(contractRepository.findConfirmation(versionId, type).orElseThrow());
    }

    /** 确认载荷是否一致（M1-8）：PARTY 比主体/角色/备注，CONTENT 比备注，均 null 安全。 */
    private boolean sameConfirmationPayload(Confirmation c, String partyName, String partyRole,
            String partyRoleNote, String note) {
        return java.util.Objects.equals(c.partyName(), partyName)
                && java.util.Objects.equals(c.partyRole(), partyRole)
                && java.util.Objects.equals(c.partyRoleNote(), partyRoleNote)
                && java.util.Objects.equals(c.note(), note);
    }

    // ── 修改决定（T4.3） ─────────────────────────────────────────────

    /** 修改决定结果（复用或新决定）。 */
    public record DecisionResult(String decisionId, String resultVersionId, boolean noContentChange,
            boolean reused, int acceptedCount, int rejectedCount) {}

    /**
     * 提交修改决定（幂等，scope=SUBMIT_REVIEW_DECISION）。
     *
     * @param runId       审查运行 id（须处于 AWAITING_APPROVAL）
     * @param acceptedIds 接受的候选 candidateId 集合（其余全部拒绝）
     * @param operator    决定人（空则记为 system）
     */
    public DecisionResult applyDecision(String runId, List<String> acceptedIds, String operator) {
        List<String> sorted = acceptedIds == null ? List.of()
                : acceptedIds.stream().sorted().toList();
        String key = fingerprint.fingerprint(Map.of("runId", runId, "acceptedIds", sorted));
        DecisionResult result = tx.execute(status -> doApply(runId, sorted, operator, key));
        // 事务提交成功后才恢复图（先落库后恢复图）；resume 幂等命中返回既有版本。
        // 复用（幂等命中）时不再 resume，避免 apply_node → apply_decision 的重复触发。
        if (!result.reused()) {
            // M2-3：修改决定生成的子版本此前不重建合同索引，历史问答检索不到。
            // 派生索引构建在事务外、幂等、失败不阻断业务（标记 FAILED 并跳过检索）。
            if (result.resultVersionId() != null) {
                buildChildVersionIndex(result.resultVersionId());
            }
            runDispatcher.resumeAfterDecision(runId, sorted);
        }
        return result;
    }

    private DecisionResult doApply(String runId, List<String> acceptedIds, String operator, String key) {
        String decisionId = UUID.randomUUID().toString();
        IdempotencyService.Claim claim = idempotencyService.claimOrCreate(
                "SUBMIT_REVIEW_DECISION", key, key, "review_decision", decisionId);
        if (claim.existed()) {
            Decision existing = decisionRepository.findDecisionByRunId(runId)
                    .orElseThrow(() -> new ConflictException(ErrorCode.INTERNAL_ERROR,
                            "幂等记录指向的决定不存在：" + runId));
            return new DecisionResult(existing.id(), existing.resultVersionId(),
                    existing.noContentChange(), true, existing.acceptedCount(), existing.rejectedCount());
        }
        return doApplyNew(runId, acceptedIds, operator, decisionId, key);
    }

    private DecisionResult doApplyNew(String runId, List<String> acceptedIds, String operator,
            String decisionId, String key) {
        RunHeader run = runRepository.findRunHeader(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));
        if (!"REVIEW".equals(run.runType())) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "仅审查任务可提交修改决定");
        }
        if (!"AWAITING_APPROVAL".equals(run.status())) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "仅 AWAITING_APPROVAL 状态的运行可提交修改决定，当前：" + run.status());
        }

        List<Revision> candidates = resultRepository.findRevisionsByRunId(runId);
        // M1-3：无修改候选（如五项全 NO_ISSUE）不是错误——空候选 + 空接受集合应生成
        // no_content_change=1 的决定并完成运行；空候选 + 非空 acceptedIds 由下方
        // 「acceptedIds 含未知候选」校验拒绝（VALIDATION_ERROR）。
        String versionId = run.contractVersionId();
        ContractVersion version = contractRepository.findVersionById(versionId)
                .orElseThrow(() -> new ConflictException(ErrorCode.INTERNAL_ERROR, "运行合同版本不存在"));

        // 候选有效性复核：PROPOSED 且锚点原文/版本摘要未变，否则失效并拒绝。
        // M1-5：先收集全部失效候选，再在 REQUIRES_NEW 独立事务中持久化 INVALIDATED；
        // 本事务随后抛冲突回滚——若同事务写入，失效状态会随回滚一起消失（永远停在 PROPOSED）。
        List<Revision> invalidatedCandidates = new ArrayList<>();
        for (Revision r : candidates) {
            if (!"PROPOSED".equals(r.status())) {
                continue;
            }
            String blockText = contractRepository.findBlockText(versionId, r.anchorBlockId()).orElse(null);
            boolean shaOk = version.textSha256().equals(r.sourceTextSha256());
            boolean anchorOk = r.originalText().equals(blockText);
            if (!shaOk || !anchorOk) {
                invalidatedCandidates.add(r);
            }
        }
        if (!invalidatedCandidates.isEmpty()) {
            List<String> invalidatedIds = newTx.execute(status -> invalidatedCandidates.stream()
                    .map(r -> {
                        resultRepository.invalidateRevision(r.id(), INVALIDATION_REASON);
                        return r.candidateId();
                    })
                    .toList());
            throw new ConflictException(ErrorCode.CONFLICT,
                    "修改候选已失效（已标记 INVALIDATED），请重新审查："
                            + String.join("，", invalidatedIds));
        }

        // accepted / rejected 划分
        Set<String> acceptedSet = new HashSet<>(acceptedIds);
        Set<String> candidateIds = candidates.stream().map(Revision::candidateId)
                .collect(Collectors.toSet());
        if (!candidateIds.containsAll(acceptedSet)) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "acceptedIds 含未知候选");
        }
        List<Revision> accepted = candidates.stream()
                .filter(r -> acceptedSet.contains(r.candidateId())).toList();
        // M1-5：仅 PROPOSED 候选可被接受；旧候选（已 INVALIDATED）再次提交须拒绝，
        // 绝不把失效候选写入新正文。
        Optional<Revision> notProposed = accepted.stream()
                .filter(r -> !"PROPOSED".equals(r.status())).findFirst();
        if (notProposed.isPresent()) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "候选已失效，不可接受，请重新审查：" + notProposed.get().candidateId());
        }
        List<Revision> rejected = candidates.stream()
                .filter(r -> "PROPOSED".equals(r.status()))
                .filter(r -> !acceptedSet.contains(r.candidateId())).toList();

        // 冲突校验（仅 accepted）
        List<String> conflicts = conflictResolver.validate(accepted);
        if (!conflicts.isEmpty()) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "修改候选存在冲突：" + String.join("；", conflicts));
        }

        // 应用：全拒无内容变更；接受则按块序生成直接子版本
        String resultVersionId = null;
        boolean noContentChange = false;
        if (accepted.isEmpty()) {
            noContentChange = true;
        } else {
            List<ContractBlock> blocks = contractRepository.findBlocksByVersion(versionId);
            List<ConflictResolver.AppliedBlock> applied = conflictResolver.apply(accepted, blocks);
            resultVersionId = writeChildVersion(run, version, applied, decisionId);
        }

        String decidedBy = operator == null || operator.isBlank() ? "system" : operator;
        decisionRepository.insertReviewDecision(decisionId, runId, key, accepted.size(), rejected.size(),
                resultVersionId, noContentChange, decidedBy);
        // 回填子版本的创建决定（决定已落库，满足 fk_cv_created_decision）
        if (resultVersionId != null) {
            contractRepository.backfillChildVersionDecision(resultVersionId, decisionId);
        }
        for (Revision r : accepted) {
            decisionRepository.insertDecisionItem(decisionId, r.id(), "ACCEPTED", null);
        }
        for (Revision r : rejected) {
            decisionRepository.insertDecisionItem(decisionId, r.id(), "REJECTED", null);
        }

        // 统一走状态机：乐观锁 + 同事务写 run_status_history（不再手写 updateStatus/history）
        boolean moved = stateMachine.transition(runId,
                AgentStateMachine.RunStatus.AWAITING_APPROVAL,
                AgentStateMachine.RunStatus.COMPLETED,
                noContentChange ? "人工决定：全部拒绝，无内容变更" : "人工决定已应用，生成子版本");
        if (!moved) {
            throw new ConflictException(ErrorCode.CONFLICT, "运行状态已变化，无法完成决定");
        }

        idempotencyService.complete("SUBMIT_REVIEW_DECISION", key, decisionId);

        return new DecisionResult(decisionId, resultVersionId, noContentChange, false,
                accepted.size(), rejected.size());
    }

    /** 按块序生成直接子版本（source_kind=PASTED_TEXT），并回填 current_version_id。 */
    private String writeChildVersion(RunHeader run, ContractVersion parent,
            List<ConflictResolver.AppliedBlock> applied, String decisionId) {
        String childVersionId = UUID.randomUUID().toString();
        int versionNo = contractRepository.nextVersionNo(parent.contractId());
        String newText = applied.stream().map(ConflictResolver.AppliedBlock::text)
                .collect(Collectors.joining("\n"));
        String newSha = fingerprint.sha256Hex(newText);
        // created_by_decision_id 先置 NULL：决定（review_decision）尚未落库，两表循环外键须两段式——
        // 先建子版本（result_contract_version_id 指向它），再落决定，最后回填 created_by_decision_id。
        contractRepository.insertChildVersion(childVersionId, parent.contractId(), versionNo, parent.id(),
                "PASTED_TEXT", "TEXT", newText, newSha, newText.length(),
                DECISION_PARSER, "v1", NORMALIZATION_VERSION, null, null, run.id(), null);

        int seq = 1;
        for (ConflictResolver.AppliedBlock b : applied) {
            contractRepository.insertBlock(UUID.randomUUID().toString(), childVersionId, b.blockId(), seq,
                    "PARAGRAPH", b.text(), b.text().length(), "PASTED_TEXT", null, null, null, null,
                    seq, "{}");
            seq++;
        }
        contractRepository.updateCurrentVersion(parent.contractId(), childVersionId);
        return childVersionId;
    }

    /**
     * 重建子版本合同索引（M2-3，供历史检索 search_contract_history）。
     *
     * <p>派生索引构建在决定事务提交之后执行，幂等（Chroma/BM25 按 docId upsert），
     * 不改变 MySQL 业务事实；失败仅标记 {@code FAILED}，该版本不再参与历史检索。</p>
     */
    private void buildChildVersionIndex(String versionId) {
        try {
            List<Map<String, Object>> blocks = new ArrayList<>();
            for (ContractBlock b : contractRepository.findBlocksByVersion(versionId)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("docId", versionId + ":" + b.blockId());
                m.put("text", b.text());
                m.put("versionId", versionId);
                m.put("blockId", b.blockId());
                m.put("seqNo", b.seqNo());
                blocks.add(m);
            }
            pythonClient.contractBuild(versionId, blocks);
            contractRepository.markIndexStatus(versionId, "BUILT");
        } catch (Exception e) {
            contractRepository.markIndexStatus(versionId, "FAILED");
            log.warn("子版本 {} 索引构建失败（历史检索将跳过并降级）：{}", versionId, e.getMessage());
        }
    }

    private Map<String, Object> toMap(Confirmation c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id());
        m.put("contractVersionId", c.contractVersionId());
        m.put("confirmationType", c.confirmationType());
        m.put("partyName", c.partyName());
        m.put("partyRole", c.partyRole());
        m.put("partyRoleNote", c.partyRoleNote());
        m.put("confirmedBy", c.confirmedBy());
        m.put("confirmedAt", c.confirmedAt());
        m.put("note", c.note());
        return m;
    }
}
