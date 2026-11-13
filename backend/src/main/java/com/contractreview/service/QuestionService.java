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
import com.contractreview.persistence.KnowledgeRepository;
import com.contractreview.persistence.ResultRepository;
import com.contractreview.persistence.ResultRepository.QuestionCitation;
import com.contractreview.persistence.ResultRepository.QuestionResult;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 问答任务服务（T4.4）。
 *
 * <p>创建问答运行（run_type=QUESTION）：校验问题文本与检索范围（{@code question_task_contract}
 * ≤10 且逐版本存在），组装五要素（合同版本为空、规则版本为空，范围由扩展表固定）+ request_sha256，
 * 委托 {@link RunCoordinator} 走状态机，再经 {@link RunDispatcher} 入槽执行。</p>
 */
@Service
public class QuestionService {

    private static final Set<String> SCOPE_MODES =
            Set.of("CURRENT_CONTRACT", "HISTORY_CONTRACTS", "CURRENT_AND_HISTORY");

    /** 创建问答运行请求（幂等键由调用方生成）。 */
    public record CreateQuestionRequest(
            String questionText,
            String scopeMode,                // CURRENT_CONTRACT | HISTORY_CONTRACTS | CURRENT_AND_HISTORY
            List<String> contractVersionIds, // 检索范围（≤10，逐版本校验存在）
            List<String> selectionKinds,     // 与 contractVersionIds 对齐的 CURRENT/HISTORY，缺省 HISTORY
            String relatedRunId,             // 补充信息时关联原问题
            String knowledgeBaseVersionId,   // 可选，默认 ACTIVE
            String modelProfileId,           // 可选，默认离线替身；选 LIVE 档案走真实模型
            String idempotencyKey) {}

    private final ContractRepository contractRepository;
    private final KnowledgeRepository knowledgeRepository;
    private final ConfigRepository configRepository;
    private final RunCoordinator runCoordinator;
    private final RunDispatcher runDispatcher;
    private final RequestFingerprint fingerprint;
    private final RunRepository runRepository;
    private final ResultRepository resultRepository;

    private final JsonMapper mapper = Json.MAPPER;

    public QuestionService(ContractRepository contractRepository,
            KnowledgeRepository knowledgeRepository, ConfigRepository configRepository,
            RunCoordinator runCoordinator, RunDispatcher runDispatcher,
            RequestFingerprint fingerprint, RunRepository runRepository,
            ResultRepository resultRepository) {
        this.contractRepository = contractRepository;
        this.knowledgeRepository = knowledgeRepository;
        this.configRepository = configRepository;
        this.runCoordinator = runCoordinator;
        this.runDispatcher = runDispatcher;
        this.fingerprint = fingerprint;
        this.runRepository = runRepository;
        this.resultRepository = resultRepository;
    }

    /**
     * 创建问答运行（run_type=QUESTION，mode=OFFLINE）。
     *
     * @return runId（幂等命中时返回旧 runId）
     */
    public String createQuestionRun(CreateQuestionRequest req) {
        if (req.questionText() == null || req.questionText().isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "问题文本 questionText 必填");
        }
        String scopeMode = req.scopeMode() == null || req.scopeMode().isBlank()
                ? "CURRENT_CONTRACT" : req.scopeMode();
        if (!SCOPE_MODES.contains(scopeMode)) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "未知范围模式：" + scopeMode);
        }

        List<String> versionIds = req.contractVersionIds() == null ? List.of() : req.contractVersionIds();
        if (versionIds.size() > 10) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "检索范围最多 10 个合同版本");
        }
        // M3-2：检索范围必须非空；逐版本校验存在并判定是否当前版本
        if (versionIds.isEmpty()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "检索范围至少需要一个合同版本");
        }
        List<Boolean> currents = new ArrayList<>();
        for (String vid : versionIds) {
            contractRepository.findVersionById(vid).orElseThrow(() ->
                    new ConflictException(ErrorCode.NOT_FOUND, "合同版本不存在：" + vid));
            currents.add(contractRepository.isCurrentVersion(vid));
        }
        validateScope(scopeMode, versionIds, currents);
        List<String> kinds = resolveKinds(req.selectionKinds(), versionIds, currents);

        String kbVersionId = req.knowledgeBaseVersionId() != null ? req.knowledgeBaseVersionId()
                : knowledgeRepository.findActiveKbVersionId()
                        .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "无 ACTIVE 知识库版本"));
        knowledgeRepository.findKbVersionById(kbVersionId)
                .filter(v -> "ACTIVE".equals(v.status()))
                .orElseThrow(() -> new ConflictException(ErrorCode.CONFLICT,
                        "知识库版本非 ACTIVE：" + kbVersionId));

        // M5：默认离线替身；显式选择 LIVE 档案（如 DeepSeek）时走真实模型
        String modelProfileId = req.modelProfileId() != null ? req.modelProfileId()
                : OfflineModel.DUMMY_PROFILE_ID;
        ModelProfile profile = configRepository.findModelById(modelProfileId)
                .orElseThrow(() -> new ConflictException(ErrorCode.MODEL_DISABLED,
                        "模型配置不存在：" + modelProfileId));
        if (!profile.enabled()) {
            throw new ConflictException(ErrorCode.MODEL_DISABLED,
                    "模型未启用：" + modelProfileId);
        }
        String runMode = "OFFLINE_DUMMY".equals(profile.mode()) ? "OFFLINE" : "LIVE";

        LocalDate queryDate = resolveQueryDate(req.relatedRunId());
        String requestSha256 = buildRequestSha256(req.questionText(), scopeMode, versionIds,
                kinds, req.relatedRunId(), kbVersionId, profile.profileCode(), queryDate);

        String runId = runCoordinator.createRun(new RunCoordinator.CreateRunRequest(
                "QUESTION", runMode, null, kbVersionId, null,
                modelProfileId, profile.profileCode(), queryDate, requestSha256,
                null, null, null, null,
                req.questionText(), scopeMode, req.relatedRunId(),
                versionIds, kinds, req.idempotencyKey()));

        runDispatcher.dispatch(runId);
        return runId;
    }

    /** 查询问答结果：业务状态 + 回答/说明 + 实际检索范围 + 引用。 */
    public Map<String, Object> getQuestionResult(String runId) {
        RunHeader run = runRepository.findRunHeader(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));
        QuestionResult result = resultRepository.findQuestionResultByRunId(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "问答结果尚未生成"));

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", runId);
        m.put("status", run.status());
        m.put("businessStatus", result.businessStatus());
        m.put("answerText", result.answerText());
        m.put("insufficientReason", result.insufficientReason());
        m.put("neededInfo", result.neededInfo());
        m.put("failureReason", result.failureReason());
        m.put("retrievalScope", parseJson(result.retrievalScopeJson()));
        m.put("supplementStatus", result.supplementStatus());

        List<Map<String, Object>> citations = new ArrayList<>();
        for (QuestionCitation c : resultRepository.findQuestionCitationsByRunId(runId)) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("docId", docIdOf(c));
            cm.put("sourceType", c.sourceType());
            cm.put("sourceVersionId", c.sourceVersionId());
            cm.put("quote", c.quoteText());
            cm.put("usageType", c.usageType());
            citations.add(cm);
        }
        m.put("citations", citations);
        return m;
    }

    private String docIdOf(QuestionCitation c) {
        if ("KNOWLEDGE_CHUNK".equals(c.sourceType())) {
            return c.sourceRef();
        }
        return c.sourceVersionId() + ":" + c.sourceRef();
    }

    /**
     * 校验范围模式与所选版本当前性一致（M3-2）。
     *
     * <p>空范围已在入口拒绝；此处按 scope 校验：CURRENT_CONTRACT 至少一个当前版本；
     * CURRENT_AND_HISTORY 必须同时含当前与历史版本；HISTORY_CONTRACTS 至少一个版本（已保证）。</p>
     */
    private void validateScope(String scopeMode, List<String> versionIds, List<Boolean> currents) {
        long currentCount = currents.stream().filter(Boolean::booleanValue).count();
        switch (scopeMode) {
            case "CURRENT_CONTRACT" -> {
                if (currentCount == 0) {
                    throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                            "CURRENT_CONTRACT 必须包含至少一个当前合同版本");
                }
            }
            case "CURRENT_AND_HISTORY" -> {
                if (currentCount == 0 || currentCount == versionIds.size()) {
                    throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                            "CURRENT_AND_HISTORY 必须同时包含当前与历史版本");
                }
            }
            default -> { /* HISTORY_CONTRACTS：至少一个版本已由非空保证 */ }
        }
    }

    /**
     * 解析选择类型（CURRENT/HISTORY）：以版本实际状态为准，显式传入的类型须与实际一致。
     */
    private List<String> resolveKinds(List<String> kinds, List<String> versionIds, List<Boolean> currents) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < versionIds.size(); i++) {
            String actual = currents.get(i) ? "CURRENT" : "HISTORY";
            if (kinds != null && i < kinds.size() && kinds.get(i) != null) {
                String provided = kinds.get(i);
                if (!"CURRENT".equals(provided) && !"HISTORY".equals(provided)) {
                    throw new ConflictException(ErrorCode.VALIDATION_ERROR, "未知选择类型：" + provided);
                }
                if (!provided.equals(actual)) {
                    throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                            "选择类型与版本实际状态不一致：" + versionIds.get(i));
                }
            }
            out.add(actual);
        }
        return out;
    }

    /**
     * 解析查询日期（M3-2）：补充信息任务（relatedRunId 非空）关联原任务，
     * 原任务的查询日期不得被改写，新任务沿用原查询日期；独立问答用当天。
     */
    private LocalDate resolveQueryDate(String relatedRunId) {
        if (relatedRunId == null || relatedRunId.isBlank()) {
            return LocalDate.now();
        }
        RunHeader related = runRepository.findRunHeader(relatedRunId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND,
                        "关联原任务不存在：" + relatedRunId));
        if (!"QUESTION".equals(related.runType())) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "关联任务必须是问答任务：" + relatedRunId);
        }
        return related.queryDate();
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

    private String buildRequestSha256(String questionText, String scopeMode, List<String> versionIds,
            List<String> kinds, String relatedRunId, String kbVersionId, String modelIdentifier,
            LocalDate queryDate) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("questionText", questionText);
        canonical.put("scopeMode", scopeMode);
        canonical.put("contractVersionIds", versionIds);
        canonical.put("selectionKinds", kinds);
        canonical.put("relatedRunId", relatedRunId);
        canonical.put("knowledgeBaseVersionId", kbVersionId);
        canonical.put("modelIdentifier", modelIdentifier);
        canonical.put("queryDate", queryDate.toString());
        return fingerprint.fingerprint(canonical);
    }
}
