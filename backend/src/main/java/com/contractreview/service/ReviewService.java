package com.contractreview.service;

import com.contractreview.agent.RunCoordinator;
import com.contractreview.agent.RunDispatcher;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.Json;
import com.contractreview.common.OfflineModel;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.persistence.ConfigRepository;
import com.contractreview.persistence.ConfigRepository.ModelProfile;
import com.contractreview.persistence.ContractRepository;
import com.contractreview.persistence.ContractRepository.Confirmation;
import com.contractreview.persistence.ContractRepository.ContractVersion;
import com.contractreview.persistence.DecisionRepository;
import com.contractreview.persistence.DecisionRepository.DecisionItem;
import com.contractreview.persistence.KnowledgeRepository;
import com.contractreview.persistence.ResultRepository;
import com.contractreview.persistence.ResultRepository.Revision;
import com.contractreview.persistence.ResultRepository.ReviewResult;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审查任务服务（T2.5/T2.8）。
 *
 * <p>创建审查运行：校验正文 + 主体双确认（CONTENT/PARTY）、规则版本、知识库版本、模型配置，
 * 组装五要素 + request_sha256，委托 {@link RunCoordinator} 走状态机（QUEUED），再经
 * {@link RunDispatcher} 入槽执行。校验通过进入 COMPLETED 的闭环在阶段④（T4.x）。</p>
 */
@Service
public class ReviewService {

    /** 创建审查运行请求（幂等键由调用方生成）。 */
    public record CreateReviewRequest(
            String contractVersionId,
            String contentConfirmationId,
            String partyConfirmationId,
            String knowledgeBaseVersionId,  // 可选，默认 ACTIVE
            String reviewRuleVersionId,     // 可选，默认 ACTIVE
            String modelProfileId,          // 可选，默认离线替身
            String idempotencyKey) {}

    private final ContractRepository contractRepository;
    private final ConfigRepository configRepository;
    private final KnowledgeRepository knowledgeRepository;
    private final RunCoordinator runCoordinator;
    private final RunDispatcher runDispatcher;
    private final RequestFingerprint fingerprint;
    private final RunRepository runRepository;
    private final ResultRepository resultRepository;
    private final DecisionRepository decisionRepository;

    private final JsonMapper mapper = Json.MAPPER;

    public ReviewService(ContractRepository contractRepository, ConfigRepository configRepository,
            KnowledgeRepository knowledgeRepository, RunCoordinator runCoordinator,
            RunDispatcher runDispatcher, RequestFingerprint fingerprint,
            RunRepository runRepository, ResultRepository resultRepository,
            DecisionRepository decisionRepository) {
        this.contractRepository = contractRepository;
        this.configRepository = configRepository;
        this.knowledgeRepository = knowledgeRepository;
        this.runCoordinator = runCoordinator;
        this.runDispatcher = runDispatcher;
        this.fingerprint = fingerprint;
        this.runRepository = runRepository;
        this.resultRepository = resultRepository;
        this.decisionRepository = decisionRepository;
    }

    /**
     * 创建审查运行（run_type=REVIEW，mode=OFFLINE）。
     *
     * @return runId（幂等命中时返回旧 runId）
     */
    public String createReviewRun(CreateReviewRequest req) {
        contractRepository.findVersionById(req.contractVersionId())
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND,
                        "合同版本不存在：" + req.contractVersionId()));

        // 正文 + 主体双确认（CONTENT/PARTY），确认记录必须属于当前版本
        Confirmation content = requireConfirmation(req.contractVersionId(),
                req.contentConfirmationId(), "CONTENT");
        Confirmation party = requireConfirmation(req.contractVersionId(),
                req.partyConfirmationId(), "PARTY");

        String ruleVersionId = req.reviewRuleVersionId() != null ? req.reviewRuleVersionId()
                : configRepository.findActiveRuleVersionId()
                        .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "无 ACTIVE 规则版本"));
        // M1-8：规则版本必须存在且 ACTIVE（与知识库版本校验对齐）
        if (!configRepository.isActiveRuleVersion(ruleVersionId)) {
            throw new ConflictException(ErrorCode.CONFLICT, "审查规则版本非 ACTIVE：" + ruleVersionId);
        }

        String kbVersionId = req.knowledgeBaseVersionId() != null ? req.knowledgeBaseVersionId()
                : knowledgeRepository.findActiveKbVersionId()
                        .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "无 ACTIVE 知识库版本"));
        knowledgeRepository.findKbVersionById(kbVersionId)
                .filter(v -> "ACTIVE".equals(v.status()))
                .orElseThrow(() -> new ConflictException(ErrorCode.CONFLICT,
                        "知识库版本非 ACTIVE：" + kbVersionId));

        String modelProfileId = req.modelProfileId() != null ? req.modelProfileId() : OfflineModel.DUMMY_PROFILE_ID;
        ModelProfile profile = configRepository.findModelById(modelProfileId)
                .orElseThrow(() -> new ConflictException(ErrorCode.MODEL_DISABLED,
                        "模型配置不存在：" + modelProfileId));
        if (!profile.enabled()) {
            throw new ConflictException(ErrorCode.MODEL_DISABLED,
                    "模型未启用：" + modelProfileId);
        }
        // M5：mode 按 profile 的 mode 映射（OFFLINE_DUMMY→OFFLINE，LIVE→LIVE）
        String runMode = "OFFLINE_DUMMY".equals(profile.mode()) ? "OFFLINE" : "LIVE";

        LocalDate queryDate = LocalDate.now();
        String requestSha256 = buildRequestSha256(req.contractVersionId(), content, party,
                kbVersionId, ruleVersionId, modelProfileId, profile.profileCode(), queryDate);

        String runId = runCoordinator.createRun(new RunCoordinator.CreateRunRequest(
                "REVIEW", runMode, req.contractVersionId(), kbVersionId, ruleVersionId,
                modelProfileId, profile.profileCode(), queryDate, requestSha256,
                party.partyName(), party.partyRole(), content.id(), party.id(),
                null, null, null, null, null, req.idempotencyKey()));

        // 入槽执行（异步；槽满则保持 QUEUED）
        runDispatcher.dispatch(runId);
        return runId;
    }

    /** 查询审查结果（报告 + 修改候选 + 已作出的决定，若有）。 */
    public Map<String, Object> getResult(String runId) {
        RunHeader run = runRepository.findRunHeader(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));
        ReviewResult result = resultRepository.findReviewResultByRunId(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "审查结果尚未生成"));

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", runId);
        m.put("status", run.status());
        Map<String, Object> report = new LinkedHashMap<>(parseJson(result.reportJson()));
        Object clauseLegal = report.remove("clauseLegal");
        m.put("report", report);
        if (clauseLegal != null) m.put("clauseLegal", clauseLegal);

        // 修改候选（含 candidateId，人工确认/决定以 candidateId 为键）
        Map<String, String> idToCandidate = new HashMap<>();
        List<Map<String, Object>> revisions = new ArrayList<>();
        for (Revision r : resultRepository.findRevisionsByRunId(runId)) {
            idToCandidate.put(r.id(), r.candidateId());
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("candidateId", r.candidateId());
            rm.put("ruleId", r.ruleId());
            rm.put("operation", r.operation());
            rm.put("anchorBlockId", r.anchorBlockId());
            rm.put("originalText", r.originalText());
            rm.put("replacementText", r.replacementText());
            rm.put("reason", r.reason());
            rm.put("status", r.status());
            revisions.add(rm);
        }
        m.put("revisions", revisions);

        decisionRepository.findDecisionByRunId(runId).ifPresent(d -> {
            Map<String, Object> dm = new LinkedHashMap<>();
            dm.put("decisionId", d.id());
            dm.put("acceptedCount", d.acceptedCount());
            dm.put("rejectedCount", d.rejectedCount());
            dm.put("resultVersionId", d.resultVersionId());
            dm.put("noContentChange", d.noContentChange());
            dm.put("decidedBy", d.decidedBy());
            dm.put("decidedAt", d.decidedAt());
            List<Map<String, Object>> items = new ArrayList<>();
            for (DecisionItem it : decisionRepository.findItemsByDecisionId(d.id())) {
                Map<String, Object> im = new LinkedHashMap<>();
                im.put("candidateId", idToCandidate.get(it.revisionId()));
                im.put("decision", it.decision());
                im.put("note", it.note());
                items.add(im);
            }
            dm.put("items", items);
            m.put("decision", dm);
        });
        return m;
    }

    private Map<String, Object> parseJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (JacksonException e) {
            return Map.of();
        }
    }

    private Confirmation requireConfirmation(String versionId, String confirmationId, String type) {
        if (confirmationId == null || confirmationId.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "缺少 " + type + " 确认");
        }
        Confirmation c = contractRepository.findConfirmation(versionId, type)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, type + " 确认不存在"));
        if (!c.id().equals(confirmationId)) {
            throw new ConflictException(ErrorCode.CONFLICT, type + " 确认 id 与当前版本不匹配");
        }
        return c;
    }

    private String buildRequestSha256(String contractVersionId, Confirmation content,
            Confirmation party, String kbVersionId, String ruleVersionId, String modelProfileId,
            String modelIdentifier, LocalDate queryDate) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("contractVersionId", contractVersionId);
        canonical.put("contentConfirmationId", content.id());
        canonical.put("partyConfirmationId", party.id());
        canonical.put("partyName", party.partyName());
        canonical.put("partyRole", party.partyRole());
        canonical.put("knowledgeBaseVersionId", kbVersionId);
        canonical.put("reviewRuleVersionId", ruleVersionId);
        canonical.put("modelProfileId", modelProfileId);
        canonical.put("modelIdentifier", modelIdentifier);
        canonical.put("queryDate", queryDate.toString());
        return fingerprint.fingerprint(canonical);
    }
}
