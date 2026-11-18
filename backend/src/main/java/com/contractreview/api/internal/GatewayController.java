package com.contractreview.api.internal;

import com.contractreview.agent.RunLimits;
import com.contractreview.agent.ToolAllowlist;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.WarningsJson;
import com.contractreview.gateway.ModelGatewayService;
import com.contractreview.gateway.ToolGatewayService;
import com.contractreview.persistence.ContractRepository;
import com.contractreview.persistence.ContractRepository.ContractBlock;
import com.contractreview.persistence.ContractRepository.ContractVersion;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import com.contractreview.service.ApprovalService;
import com.contractreview.service.KnowledgeReferenceResolver;
import com.contractreview.service.ReviewClauseLegalService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内部网关（Python → Java 反向调用，仅 127.0.0.1 内部网络）。
 *
 * <p>契约 F1（T2.4）：{@code POST /internal/gateway/run/{id}/context}、
 * {@code POST /internal/gateway/model/call}、{@code POST /internal/gateway/tools/execute}；
 * mcp 相关在阶段⑤启用。携带 {@code INTERNAL_TOKEN} 鉴权。</p>
 */
@RestController
@RequestMapping("/internal/gateway")
public class GatewayController {

    /** 计数上限（与 agent_run 的 DB CHECK 对齐）。 */
    private static final Map<String, Object> LIMITS = Map.of(
            "modelRounds", RunLimits.MODEL_ROUNDS,
            "toolCalls", RunLimits.TOOL_CALLS,
            "structureRetries", RunLimits.STRUCTURE_RETRIES,
            "searches", RunLimits.SEARCHES,
            "fetches", RunLimits.FETCHES);

    private final ModelGatewayService modelGatewayService;
    private final ToolGatewayService toolGatewayService;
    private final ToolAllowlist toolAllowlist;
    private final RunRepository runRepository;
    private final ContractRepository contractRepository;
    private final KnowledgeReferenceResolver referenceResolver;
    private final ApprovalService approvalService;

    public GatewayController(ModelGatewayService modelGatewayService, ToolGatewayService toolGatewayService,
            ToolAllowlist toolAllowlist, RunRepository runRepository, ContractRepository contractRepository,
            KnowledgeReferenceResolver referenceResolver, ApprovalService approvalService) {
        this.modelGatewayService = modelGatewayService;
        this.toolGatewayService = toolGatewayService;
        this.toolAllowlist = toolAllowlist;
        this.runRepository = runRepository;
        this.contractRepository = contractRepository;
        this.referenceResolver = referenceResolver;
        this.approvalService = approvalService;
    }

    /** 模型单次调用请求。 */
    public record ModelCallRequest(String runId, int stepNo,
            List<Map<String, Object>> messages, List<Map<String, Object>> tools) {}

    /** 工具执行请求。 */
    public record ToolExecuteRequest(String runId, String tool, Map<String, Object> arguments) {}

    /** 固定五要素 + 合同 Document + 允许工具清单 + 计数上限。 */
    @PostMapping("/run/{runId}/context")
    public Map<String, Object> context(@PathVariable String runId) {
        RunHeader run = runRepository.findRunHeader(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("runId", run.id());
        response.put("runType", run.runType());
        response.put("contractVersionId", run.contractVersionId());
        response.put("knowledgeBaseVersionId", run.knowledgeBaseVersionId());
        response.put("ruleVersionId", run.reviewRuleVersionId());
        response.put("modelId", run.modelProfileId());
        response.put("queryDate", run.queryDate());
        response.put("allowedTools", toolAllowlist.allowedTools(runId));
        response.put("limits", LIMITS);

        // 审查任务：下发合同 Document；问答任务：合同版本为空，范围由 question_task_contract 固定。
        if ("REVIEW".equals(run.runType())) {
            ContractVersion version = contractRepository.findVersionById(run.contractVersionId())
                    .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "合同版本不存在"));
            List<ContractBlock> blocks = contractRepository.findBlocksByVersion(version.id());
            response.put("document", buildDocument(version, blocks));
            if ("LIVE".equals(run.mode())) {
                response.put("legalReview", ReviewClauseLegalService.plan(blocks, null));
                Map<String, Object> limits = new LinkedHashMap<>(LIMITS);
                limits.put("searches", RunLimits.REVIEW_SEARCHES);
                response.put("limits", limits);
            }
        } else {
            Map<String, Object> question = new LinkedHashMap<>();
            runRepository.findQuestionTask(runId).ifPresent(q -> {
                question.put("questionText", q.questionText());
                question.put("scopeMode", q.scopeMode());
                question.put("relatedRunId", q.relatedRunId());
            });
            question.put("contractVersionIds", runRepository.findQuestionContractVersionIds(runId));
            response.put("question", question);
        }
        return response;
    }

    private Map<String, Object> buildDocument(ContractVersion version, List<ContractBlock> contractBlocks) {
        String title = contractRepository.findContractTitle(version.contractId()).orElse("");
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("name", title);
        document.put("format", version.sourceFormat().toLowerCase());
        List<Map<String, Object>> blocks = new ArrayList<>();
        for (ContractBlock b : contractBlocks) {
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("id", b.blockId());
            block.put("text", b.text());
            block.put("source", b.source());
            block.put("page", b.page());
            blocks.add(block);
        }
        document.put("blocks", blocks);
        document.put("sha256", version.textSha256());
        document.put("warnings", WarningsJson.parse(version.extractionWarnings()));
        return document;
    }

    /** 模型单次调用（claim → RESERVED → SENDING → 单次 .call() → DONE/FAILED/UNCERTAIN）。 */
    @PostMapping("/model/call")
    public Map<String, Object> modelCall(@RequestBody ModelCallRequest request) {
        return modelGatewayService.call(request.runId(), request.stepNo(),
                request.messages(), request.tools());
    }

    /** 工具执行（v1 仅 4 审查工具，其余 TOOL_DISABLED）。 */
    @PostMapping("/tools/execute")
    public Map<String, Object> toolExecute(@RequestBody ToolExecuteRequest request) {
        return toolGatewayService.execute(request.runId(), request.tool(), request.arguments());
    }

    /** 修改决定应用（resume 时 apply_node 调用，幂等命中返回既有版本）。 */
    public record ApplyDecisionRequest(String runId, List<String> acceptedIds, String operator) {}

    @PostMapping("/review/apply-decision")
    public Map<String, Object> applyDecision(@RequestBody ApplyDecisionRequest request) {
        ApprovalService.DecisionResult result = approvalService.applyDecision(
                request.runId(), request.acceptedIds(), request.operator());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("decisionId", result.decisionId());
        m.put("resultVersionId", result.resultVersionId());
        m.put("noContentChange", result.noContentChange());
        m.put("reused", result.reused());
        return m;
    }

    /** 知识补读（read-reference 经 Java 网关）：读完整条文/相邻段落。 */
    @PostMapping("/knowledge/reference")
    public Map<String, Object> knowledgeReference(@RequestBody Map<String, String> body) {
        String scope = body.getOrDefault("scope", "kb");
        if (!"kb".equals(scope)) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "read-reference 仅支持 kb scope");
        }
        return referenceResolver.readKb(body.get("referenceId"), body.get("kbVersionId"));
    }

}
