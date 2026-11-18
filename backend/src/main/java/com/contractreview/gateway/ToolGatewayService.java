package com.contractreview.gateway;

import com.contractreview.agent.ToolAllowlist;
import com.contractreview.common.Json;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.WarningsJson;
import com.contractreview.mcp.McpGatewayService;
import com.contractreview.persistence.ConfigRepository;
import com.contractreview.persistence.ConfigRepository.Rule;
import com.contractreview.persistence.ContractRepository;
import com.contractreview.persistence.ContractRepository.ContractBlock;
import com.contractreview.persistence.ContractRepository.ContractVersion;
import com.contractreview.persistence.KnowledgeRepository;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeBaseVersion;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeChunk;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeSnapshot;
import com.contractreview.persistence.ResultRepository;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.RetrieveHit;
import com.contractreview.python.PythonClient.RetrieveResponse;
import com.contractreview.service.KnowledgeHitResolver;
import com.contractreview.service.KnowledgeReferenceResolver;
import com.contractreview.service.ReviewClauseLegalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 工具网关（T2.4/T4.1）。
 *
 * <p>{@code POST /internal/gateway/tools/execute}：按 {@link ToolAllowlist} 授权、
 * 逐调用原子递增工具计数（16 上限）、执行并审计。串行执行，错误码
 * TOOL_NOT_ALLOWED / LIMIT_EXCEEDED / TOOL_DISABLED。</p>
 *
 * <p>T4.1：{@code read_contract_blocks} 在返回前 upsert {@code run_block_coverage}；
 * {@code submit_review} 走「Python 快校验 + Java 权威落库复验」双闸门——覆盖=全块才允许
 * MISSING/NO_ISSUE、引用须为合同块真实子串、候选 source_sha256 与原文须绑定当前版本，
 * 五项各一次，同事务写 review_result/finding/citation/revision。</p>
 */
@Service
public class ToolGatewayService {

    private static final Logger log = LoggerFactory.getLogger(ToolGatewayService.class);

    private static final int SEARCH_LIMIT = 30;
    private static final int DEFAULT_TOP_K = 5;
    private static final String CITATION_SOURCE = "CONTRACT_BLOCK";

    private final ToolAllowlist toolAllowlist;
    private final RunRepository runRepository;
    private final ConfigRepository configRepository;
    private final ContractRepository contractRepository;
    private final KnowledgeRepository knowledgeRepository;
    private final ResultRepository resultRepository;
    private final PythonClient pythonClient;
    private final McpGatewayService mcpGateway;
    private final OfficialWebGatewayService officialWebGateway;
    private final RequestFingerprint fingerprint;
    private final KnowledgeHitResolver hitResolver;
    private final KnowledgeReferenceResolver referenceResolver;
    private final TransactionTemplate tx;

    private final JsonMapper mapper = Json.MAPPER;

    public ToolGatewayService(ToolAllowlist toolAllowlist, RunRepository runRepository,
            ConfigRepository configRepository, ContractRepository contractRepository,
            KnowledgeRepository knowledgeRepository, ResultRepository resultRepository,
            PythonClient pythonClient, McpGatewayService mcpGateway,
            OfficialWebGatewayService officialWebGateway, RequestFingerprint fingerprint,
            KnowledgeHitResolver hitResolver, KnowledgeReferenceResolver referenceResolver,
            PlatformTransactionManager transactionManager) {
        this.toolAllowlist = toolAllowlist;
        this.runRepository = runRepository;
        this.configRepository = configRepository;
        this.contractRepository = contractRepository;
        this.knowledgeRepository = knowledgeRepository;
        this.resultRepository = resultRepository;
        this.pythonClient = pythonClient;
        this.mcpGateway = mcpGateway;
        this.officialWebGateway = officialWebGateway;
        this.fingerprint = fingerprint;
        this.hitResolver = hitResolver;
        this.referenceResolver = referenceResolver;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * 执行工具（契约 F1 {@code POST /internal/gateway/tools/execute}）。
     *
     * @return 工具结果（{@code {blocks:[...]}} / rules 对象 / Review / Answer）
     */
    public Map<String, Object> execute(String runId, String tool, Map<String, Object> arguments) {
        if (!toolAllowlist.isAllowed(runId, tool)) {
            throw new ConflictException(ErrorCode.TOOL_NOT_ALLOWED, "工具未在当前任务授权清单内：" + tool);
        }
        if (!runRepository.tryStartToolCall(runId, tool)) {
            throw new ConflictException(ErrorCode.LIMIT_EXCEEDED, "工具调用次数达到执行上限");
        }

        RunHeader run = runRepository.findRunHeader(runId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "运行不存在：" + runId));

        try {
            // 终态运行拒绝再写入（异常经 catch 退回工具计数），防超时判 FAILED 后残留 Python 图继续落库。
            rejectIfTerminal(run);
            return switch (tool) {
                case "read_contract_blocks" -> readBlocks(run, arguments);
                case "search_contract" -> search(run, arguments);
                case "get_review_rules" -> reviewRules(run, arguments);
                case "submit_review" -> submitReview(run, arguments);
                case "retrieve_knowledge" -> retrieveKnowledge(run, arguments);
                case "search_contract_history" -> searchContractHistory(run, arguments);
                case "read_reference" -> readReference(run, arguments);
                case "submit_answer" -> submitAnswer(run, arguments);
                case "search_legal_references" -> mcpGateway.searchLegalReferences(run.id(), arguments);
                case "get_legal_reference" -> mcpGateway.getLegalReference(run.id(), arguments);
                case "search_official_sources" -> officialWebGateway.searchOfficialSources(run.id(), arguments);
                case "fetch_official_source" -> officialWebGateway.fetchOfficialSource(run.id(), arguments);
                default -> throw new ConflictException(ErrorCode.TOOL_DISABLED, "工具已禁用：" + tool);
            };
        } catch (RuntimeException e) {
            // 失败退费（M6）：工具未成功执行则不计入 16 次配额（UNCERTAIN 语义仅在模型网关）
            runRepository.decrementToolCalls(runId);
            throw e;
        }
    }

    /** 终态运行（COMPLETED/FAILED）拒绝再写入：防超时判 FAILED 后残留 Python 图继续落库。 */
    private void rejectIfTerminal(RunHeader run) {
        if ("COMPLETED".equals(run.status()) || "FAILED".equals(run.status())) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "运行已终态（" + run.status() + "），拒绝工具调用");
        }
    }

    private Map<String, Object> readBlocks(RunHeader run, Map<String, Object> arguments) {
        String versionId = requireContractVersion(run);
        List<String> blockIds = stringList(arguments.get("block_ids"));
        List<Map<String, Object>> blocks = new ArrayList<>();
        for (ContractBlock b : contractRepository.findBlocksByIds(versionId, blockIds)) {
            // 读即覆盖：upsert run_block_coverage（首次读序号取小、最近读取大、计数累加）
            resultRepository.upsertRunBlockCoverage(run.id(), versionId, b.blockId(), b.seqNo());
            blocks.add(blockMap(b));
        }
        return Map.of("blocks", blocks);
    }

    private Map<String, Object> search(RunHeader run, Map<String, Object> arguments) {
        String versionId = requireContractVersion(run);
        Object q = arguments == null ? null : arguments.get("query");
        String query = q == null ? "" : q.toString();
        List<Map<String, Object>> blocks = new ArrayList<>();
        for (ContractBlock b : contractRepository.searchBlocks(versionId, query, SEARCH_LIMIT)) {
            blocks.add(blockMap(b));
        }
        return Map.of("blocks", blocks);
    }

    private Map<String, Object> reviewRules(RunHeader run, Map<String, Object> arguments) {
        String versionId = run.reviewRuleVersionId();
        if (versionId == null) {
            throw new ConflictException(ErrorCode.NOT_FOUND, "运行未绑定规则版本");
        }
        List<String> ruleIds = stringList(arguments == null ? null : arguments.get("rule_ids"));
        List<Map<String, Object>> rules = new ArrayList<>();
        for (Rule r : configRepository.findRulesByVersion(versionId)) {
            if (ruleIds.isEmpty() || ruleIds.contains(r.ruleId())) {
                rules.add(ruleMap(r));
            }
        }
        return Map.of("rules", rules);
    }

    /** 检索已发布参考资料（运行固定知识库版本，不要求 ACTIVE）。 */
    private Map<String, Object> retrieveKnowledge(RunHeader run, Map<String, Object> arguments) {
        String kbVersionId = run.knowledgeBaseVersionId();
        if (kbVersionId == null) {
            // 审查运行未绑定知识库版本属合法场景（审查为清单驱动，KB 可选）：返回空命中并
            // 显式标识，不抛错——否则真实模型合理尝试检索知识库时被计为工具失败而连续终止。
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("hits", List.of());
            empty.put("degraded", false);
            empty.put("noKbVersion", true);
            return empty;
        }
        KnowledgeBaseVersion kb = knowledgeRepository.findKbVersionById(kbVersionId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "知识库版本不存在：" + kbVersionId));
        String query = stringArg(arguments, "query");
        int topK = topKArg(arguments);
        RetrieveResponse response = pythonClient.retrieve(query, "kb", kb.versionLabel(), List.of(), topK);
        List<Map<String, Object>> hits = hitResolver.resolve(response.hits()).stream()
                .map(hitResolver::toToolHit)
                .toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("hits", hits);
        result.put("degraded", response.degraded());
        return result;
    }

    /** 只检索用户选定的历史合同版本（question_task_contract ≤10，逐版本校验存在；未建索引版本跳过并降级）。 */
    private Map<String, Object> searchContractHistory(RunHeader run, Map<String, Object> arguments) {
        List<String> versionIds = runRepository.findQuestionContractVersionIds(run.id());
        List<String> searchable = new ArrayList<>();
        boolean skipped = false;
        for (String vid : versionIds) {
            contractRepository.findVersionById(vid).orElseThrow(() ->
                    new ConflictException(ErrorCode.NOT_FOUND, "选定合同版本不存在：" + vid));
            // M2-3：仅 BUILT 版本参与检索；未建/失败版本跳过并显式降级，不返回空结果冒充无资料
            if ("BUILT".equals(contractRepository.findIndexStatus(vid).orElse("NOT_BUILT"))) {
                searchable.add(vid);
            } else {
                skipped = true;
            }
        }
        String query = stringArg(arguments, "query");
        int topK = topKArg(arguments);
        RetrieveResponse response = pythonClient.retrieve(query, "contract", null, searchable, topK);
        List<Map<String, Object>> hits = enrichContractHits(response.hits());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("hits", hits);
        result.put("degraded", skipped || response.degraded());
        return result;
    }

    /** 读取检索命中对应的完整条文（kb）或段落（contract）并保留定位。 */
    private Map<String, Object> readReference(RunHeader run, Map<String, Object> arguments) {
        Object refObj = arguments == null ? null : arguments.get("reference_id");
        String referenceId = refObj == null ? null : refObj.toString();
        if (referenceId == null || referenceId.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "read_reference 需要 reference_id");
        }
        Object scopeObj = arguments.get("scope");
        String scope = scopeObj == null ? "kb" : scopeObj.toString();
        return "contract".equals(scope)
                ? readContractReference(run, referenceId)
                : readKbReference(run, referenceId);
    }

    /** M1-4：合同补读只允许当前运行允许的版本（审查=本 run 版本，问答=选定历史版本）。 */
    private Map<String, Object> readContractReference(RunHeader run, String referenceId) {
        int idx = referenceId.indexOf(':');
        if (idx <= 0) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "referenceId 应为 versionId:blockId：" + referenceId);
        }
        String versionId = referenceId.substring(0, idx);
        String blockId = referenceId.substring(idx + 1);
        List<String> allowed = allowedContractVersionIds(run);
        if (!allowed.contains(versionId)) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "合同版本不在当前运行允许范围：" + versionId);
        }
        ContractBlock block = contractRepository.findBlocksByIds(versionId, List.of(blockId)).stream()
                .findFirst().orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND,
                        "合同块不存在：" + referenceId));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("referenceId", referenceId);
        result.put("versionId", versionId);
        result.put("blockId", blockId);
        result.put("text", block.text());
        result.put("source", block.source());
        return result;
    }

    /** M1-4：知识补读只允许当前运行固定知识库版本的成员（且 PUBLISHED）。 */
    private Map<String, Object> readKbReference(RunHeader run, String referenceId) {
        return referenceResolver.readKb(referenceId, run.knowledgeBaseVersionId());
    }

    /** 当前运行允许读取的合同版本范围。 */
    private List<String> allowedContractVersionIds(RunHeader run) {
        if ("QUESTION".equals(run.runType())) {
            return runRepository.findQuestionContractVersionIds(run.id());
        }
        return run.contractVersionId() == null ? List.of() : List.of(run.contractVersionId());
    }

    /**
     * 合同历史命中补全：按版本分组一次查询（每版本 1 次），避免 topK 次单块查询。
     *
     * <p>{@code question_task_contract} 上限 10，故最坏 10 次查询，与 topK 无关。</p>
     */
    private List<Map<String, Object>> enrichContractHits(List<RetrieveHit> hits) {
        Map<String, List<String>> blockIdsByVersion = new LinkedHashMap<>();
        List<String[]> parts = new ArrayList<>(hits.size());
        for (RetrieveHit hit : hits) {
            String docId = hit.docId() == null ? "" : hit.docId();
            int idx = docId.indexOf(':');
            String versionId = idx > 0 ? docId.substring(0, idx) : null;
            String blockId = idx > 0 ? docId.substring(idx + 1) : docId;
            parts.add(new String[] {versionId, blockId});
            if (versionId != null) {
                blockIdsByVersion.computeIfAbsent(versionId, k -> new ArrayList<>()).add(blockId);
            }
        }
        Map<String, ContractBlock> blocks = new LinkedHashMap<>();
        blockIdsByVersion.forEach((versionId, blockIds) ->
                contractRepository.findBlocksByIds(versionId, blockIds)
                        .forEach(b -> blocks.put(versionId + ":" + b.blockId(), b)));

        List<Map<String, Object>> out = new ArrayList<>(hits.size());
        for (int i = 0; i < hits.size(); i++) {
            String versionId = parts.get(i)[0];
            String blockId = parts.get(i)[1];
            ContractBlock block = versionId == null ? null : blocks.get(versionId + ":" + blockId);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("docId", hits.get(i).docId());
            m.put("score", hits.get(i).score());
            m.put("versionId", versionId);
            m.put("blockId", blockId);
            m.put("text", block == null ? null : block.text());
            m.put("source", block == null ? null : block.source());
            out.add(m);
        }
        return out;
    }

    /** 提交问答结果：Python 结构快校验（事务外）→ Java 权威落库复验（同事务）。 */
    private Map<String, Object> submitAnswer(RunHeader run, Map<String, Object> arguments) {
        JsonNode validated = pythonClient.validateAnswer(arguments);
        return tx.execute(status -> persistAnswer(run, validated));
    }

    private Map<String, Object> persistAnswer(RunHeader run, JsonNode validated) {
        String businessStatus = validated.path("business_status").asText();
        List<String> versionIds = runRepository.findQuestionContractVersionIds(run.id());
        KnowledgeBaseVersion kb = run.knowledgeBaseVersionId() == null ? null
                : knowledgeRepository.findKbVersionById(run.knowledgeBaseVersionId()).orElse(null);

        JsonNode citations = validated.path("citations");
        if ("ANSWERED".equals(businessStatus) && !citations.isArray()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "ANSWERED 必须至少一条引用");
        }

        String resultId = UUID.randomUUID().toString();
        resultRepository.insertQuestionResult(resultId, run.id(), businessStatus,
                nullableText(validated.path("answer_text")),
                nullableText(validated.path("insufficient_reason")),
                nullableText(validated.path("needed_info")),
                nullableText(validated.path("failure_reason")),
                retrievalScopeJson(kb, versionIds), "NOT_ATTEMPTED", null, "PASSED", null);

        int seq = 1;
        for (JsonNode c : citations) {
            ResolvedCitation rc = resolveAnswerCitation(c.path("doc_id").asText(), versionIds,
                    run.knowledgeBaseVersionId());
            String quote = c.path("quote").asText();
            if (!rc.text().contains(quote)) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                        "引用不是来源文本的真实子串：" + c.path("doc_id").asText());
            }
            long citationId = resultRepository.insertCitation(rc.sourceType(), rc.sourceRef(),
                    rc.sourceVersionId(), rc.sourceVersionLabel(), quote, fingerprint.sha256Hex(quote),
                    rc.locatorJson(), "PASSED", null);
            resultRepository.insertQuestionCitation(resultId, citationId, seq, "ANSWER_BASIS");
            seq++;
        }
        return mapper.convertValue(validated, new TypeReference<Map<String, Object>>() {});
    }

    /** 解析问答引用 docId（snapshotId:chunkId 或 versionId:blockId）到统一来源。 */
    private ResolvedCitation resolveAnswerCitation(String docId, List<String> versionIds,
            String kbVersionId) {
        int idx = docId == null ? -1 : docId.indexOf(':');
        if (idx > 0) {
            String first = docId.substring(0, idx);
            String rest = docId.substring(idx + 1);
            KnowledgeChunk chunk = knowledgeRepository.findChunkById(first, rest).orElse(null);
            if (chunk != null) {
                // M1-4：知识引用必须属于当前运行固定的知识库版本成员
                if (kbVersionId == null || !knowledgeRepository.isKbVersionMember(kbVersionId, first)) {
                    throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                            "知识引用不在当前知识库版本：" + docId);
                }
                KnowledgeSnapshot snapshot = knowledgeRepository.findSnapshotById(first).orElse(null);
                return new ResolvedCitation("KNOWLEDGE_CHUNK", docId, first,
                        snapshot == null ? null : snapshot.versionLabel(), chunk.text(),
                        chunkLocatorJson(rest, chunk.articleNo()));
            }
            if (versionIds.contains(first)) {
                ContractBlock block = contractRepository.findBlocksByIds(first, List.of(rest)).stream()
                        .findFirst().orElse(null);
                if (block != null) {
                    return new ResolvedCitation("CONTRACT_BLOCK", rest, first, null, block.text(),
                            blockLocatorJson(rest, block));
                }
            }
        }
        throw new ConflictException(ErrorCode.VALIDATION_ERROR, "引用无法定位到检索范围：" + docId);
    }

    private String retrievalScopeJson(KnowledgeBaseVersion kb, List<String> versionIds) {
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("kbVersionId", kb == null ? null : kb.id());
        scope.put("kbVersionLabel", kb == null ? null : kb.versionLabel());
        scope.put("contractVersionIds", versionIds);
        return writeJson(scope);
    }

    private String chunkLocatorJson(String chunkId, String articleNo) {
        Map<String, Object> loc = new LinkedHashMap<>();
        loc.put("chunkId", chunkId);
        loc.put("articleNo", articleNo);
        return writeJson(loc);
    }

    private String blockLocatorJson(String blockId, ContractBlock block) {
        Map<String, Object> loc = new LinkedHashMap<>();
        loc.put("blockId", blockId);
        loc.put("source", block == null ? null : block.source());
        return writeJson(loc);
    }

    private String writeJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException e) {
            log.warn("JSON 序列化失败，返回空对象：{}", e.getMessage());
            return "{}";
        }
    }

    private static String nullableText(JsonNode node) {
        return node == null || node.isNull() || node.asText().isBlank() ? null : node.asText();
    }

    private static String stringArg(Map<String, Object> arguments, String key) {
        Object v = arguments == null ? null : arguments.get(key);
        String s = v == null ? null : v.toString();
        if (s == null || s.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "缺少参数：" + key);
        }
        return s;
    }

    /** top_k 参数：钳制到 [1,20]，与 Python 侧 {@code le=20} 约定对齐。 */
    private static int topKArg(Map<String, Object> arguments) {
        Object v = arguments == null ? null : arguments.get("top_k");
        int value = DEFAULT_TOP_K;
        if (v instanceof Number n) {
            value = n.intValue();
        } else if (v != null) {
            try {
                value = Integer.parseInt(v.toString());
            } catch (NumberFormatException ignored) {
                // 回落默认值
            }
        }
        return Math.max(1, Math.min(20, value));
    }

    /** 已解析的问答引用（source_type/source_ref/source_version_id + 原文 + 定位）。 */
    private record ResolvedCitation(String sourceType, String sourceRef, String sourceVersionId,
            String sourceVersionLabel, String text, String locatorJson) {}

    /** 提交审查：Python 快校验（事务外）→ Java 权威落库复验（同事务）。 */
    private Map<String, Object> submitReview(RunHeader run, Map<String, Object> arguments) {
        String versionId = requireContractVersion(run);
        ContractVersion version = contractRepository.findVersionById(versionId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "合同版本不存在：" + versionId));

        Map<String, Object> document = buildDocument(run, version);
        List<String> seen = resultRepository.findCoveredBlockIds(run.id());

        // Python 快校验（结构/覆盖/引用/占位），失败抛 VALIDATION_ERROR
        Map<String, Object> review = new LinkedHashMap<>(arguments);
        Object clauseTopics = review.remove("clause_topics");
        JsonNode validated = pythonClient.validateReview(review, document, seen);

        // Java 权威落库复验（防伪造覆盖的最后闸门），同事务写结果族表
        return tx.execute(status -> persistReview(run, version, validated, seen, clauseTopics));
    }

    private Map<String, Object> persistReview(RunHeader run, ContractVersion version,
            JsonNode validated, List<String> seen, Object clauseTopics) {
        String versionId = version.id();
        List<ContractBlock> allBlocks = contractRepository.findBlocksByVersion(versionId);
        Map<String, String> blockTextById = allBlocks.stream()
                .collect(Collectors.toMap(ContractBlock::blockId, ContractBlock::text));
        boolean fullTextCovered = allBlocks.stream().map(ContractBlock::blockId)
                .collect(Collectors.toSet()).equals(new HashSet<>(seen));
        JsonNode findings = validated.path("findings");
        JsonNode revisions = validated.path("revisions");

        validateReview(version, findings, revisions, blockTextById, fullTextCovered, new HashSet<>(seen));

        // 落库：review_result → finding + citation + finding_citation → revision
        String resultId = UUID.randomUUID().toString();
        ObjectNode storedReport = ((ObjectNode) validated).deepCopy();
        if ("LIVE".equals(run.mode())) {
            storedReport.set("clauseLegal", mapper.valueToTree(Map.of(
                    "clauses", ReviewClauseLegalService.plan(allBlocks, clauseTopics).clauses())));
        }
        resultRepository.insertReviewResult(resultId, run.id(), versionId, run.reviewRuleVersionId(),
                "PASSED", null, fullTextCovered, seen.size(), allBlocks.size(),
                storedReport.toString());
        persistFindings(resultId, findings, allBlocks, versionId);
        persistRevisions(resultId, revisions, versionId);

        // 返回校验后的 Review（供 agent 作为 report 进入 approval interrupt）
        return mapper.convertValue(validated, new TypeReference<Map<String, Object>>() {});
    }

    /** 复验 findings（恰好五项、状态规则、引用为真实且已读覆盖）与 revisions（摘要/原文绑定锚点）。 */
    private void validateReview(ContractVersion version, JsonNode findings, JsonNode revisions,
            Map<String, String> blockTextById, boolean fullTextCovered, Set<String> seen) {
        if (!findings.isArray() || findings.size() != 5) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "审查结果必须恰好五项");
        }
        Set<String> ruleIds = new HashSet<>();
        for (JsonNode f : findings) {
            String ruleId = f.path("rule_id").asText();
            String status = f.path("status").asText();
            ruleIds.add(ruleId);

            // M1-7：MISSING 不得有证据
            if ("MISSING".equals(status) && f.path("evidence").isArray() && f.path("evidence").size() > 0) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR, "MISSING 不得伪造引用：" + ruleId);
            }
            // M1-7：MISSING/NO_ISSUE 必须全文覆盖
            if (("MISSING".equals(status) || "NO_ISSUE".equals(status)) && !fullTextCovered) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                        "MISSING/NO_ISSUE 判定前必须全文覆盖：" + ruleId);
            }
            for (JsonNode e : f.path("evidence")) {
                String blockId = e.path("block_id").asText();
                String quote = e.path("quote").asText();
                String blockText = blockTextById.get(blockId);
                if (blockText == null || !blockText.contains(quote)) {
                    throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                            "引用不是合同块的真实子串：" + blockId);
                }
                // M1-7：证据块必须属于当前版本且已读覆盖
                if (!seen.contains(blockId)) {
                    throw new ConflictException(ErrorCode.VALIDATION_ERROR, "证据块未读取覆盖：" + blockId);
                }
            }
        }
        if (ruleIds.size() != 5) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "五项检查必须各出现一次");
        }
        // M1-7：NO_ISSUE 不得产生修改候选
        for (JsonNode f : findings) {
            if ("NO_ISSUE".equals(f.path("status").asText())) {
                String ruleId = f.path("rule_id").asText();
                for (JsonNode r : revisions) {
                    if (ruleId.equals(r.path("rule_id").asText())) {
                        throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                                "NO_ISSUE 检查项不得产生修改候选：" + ruleId);
                    }
                }
            }
        }
        for (JsonNode r : revisions) {
            if (!version.textSha256().equals(r.path("source_sha256").asText())) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR, "修改候选未绑定当前版本摘要");
            }
            String blockId = r.path("block_id").asText();
            if (!r.path("original").asText().equals(blockTextById.get(blockId))) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR, "修改候选原文与目标段落不一致");
            }
        }
    }

    /** 落库五项检查与证据引用（定位 JSON 由块集反查）。 */
    private void persistFindings(String resultId, JsonNode findings, List<ContractBlock> allBlocks,
            String versionId) {
        int seq = 1;
        for (JsonNode f : findings) {
            long findingId = resultRepository.insertFinding(resultId, f.path("rule_id").asText(),
                    f.path("status").asText(), f.path("explanation").asText(), seq);
            int citSeq = 1;
            for (JsonNode e : f.path("evidence")) {
                String blockId = e.path("block_id").asText();
                String quote = e.path("quote").asText();
                long citationId = resultRepository.insertCitation(CITATION_SOURCE, blockId, versionId,
                        null, quote, fingerprint.sha256Hex(quote),
                        locatorJson(blockId, allBlocks), "PASSED", null);
                resultRepository.insertFindingCitation(findingId, citationId, "EVIDENCE", citSeq);
                citSeq++;
            }
            seq++;
        }
    }

    /** 落库修改候选（operation 映射为大写枚举）。 */
    private void persistRevisions(String resultId, JsonNode revisions, String versionId) {
        for (JsonNode r : revisions) {
            resultRepository.insertRevision(UUID.randomUUID().toString(), r.path("id").asText(),
                    resultId, r.path("rule_id").asText(), mapOperation(r.path("operation").asText()),
                    versionId, r.path("block_id").asText(), r.path("original").asText(),
                    r.path("replacement").asText(), r.path("reason").asText(),
                    r.path("source_sha256").asText());
        }
    }

    /** 组装 Python validate-review 所需 document（与 context 端点一致）。 */
    private Map<String, Object> buildDocument(RunHeader run, ContractVersion version) {
        String title = contractRepository.findContractTitle(version.contractId()).orElse("合同");
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("name", title);
        document.put("format", version.sourceFormat().toLowerCase());
        document.put("blocks", contractRepository.findBlocksByVersion(version.id()).stream()
                .map(ToolGatewayService::blockMap).toList());
        document.put("sha256", version.textSha256());
        document.put("warnings", WarningsJson.parse(version.extractionWarnings()));
        return document;
    }

    private String locatorJson(String blockId, List<ContractBlock> allBlocks) {
        ContractBlock b = allBlocks.stream().filter(x -> x.blockId().equals(blockId))
                .findFirst().orElse(null);
        return blockLocatorJson(blockId, b);
    }

    private static String mapOperation(String operation) {
        return switch (operation) {
            case "replace" -> "REPLACE";
            case "insert_before" -> "INSERT_BEFORE";
            case "insert_after" -> "INSERT_AFTER";
            default -> throw new ConflictException(ErrorCode.VALIDATION_ERROR, "未知修改操作：" + operation);
        };
    }

    private String requireContractVersion(RunHeader run) {
        String versionId = run.contractVersionId();
        if (versionId == null) {
            throw new ConflictException(ErrorCode.NOT_FOUND, "运行未绑定合同版本");
        }
        return versionId;
    }

    private static Map<String, Object> blockMap(ContractBlock b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.blockId());
        m.put("text", b.text());
        m.put("source", b.source());
        m.put("page", b.page());
        return m;
    }

    private static Map<String, Object> ruleMap(Rule r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.ruleId());
        m.put("name", r.ruleName());
        m.put("check", r.checkText());
        m.put("boundary", r.boundaryText());
        m.put("revision", r.revisionText());
        return m;
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> raw)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object o : raw) {
            if (o != null) {
                out.add(o.toString());
            }
        }
        return out;
    }
}
