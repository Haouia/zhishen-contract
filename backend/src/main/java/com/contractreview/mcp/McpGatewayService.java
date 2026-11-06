package com.contractreview.mcp;

import com.contractreview.agent.AgentStateMachine;
import com.contractreview.common.Json;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.LegalReferenceRepository;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.SupplementRepository;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 法律 MCP 网关（阶段⑤ T5.2）。
 *
 * <p>用 Spring AI MCP Client（底层 {@code io.modelcontextprotocol} 2.0.0 SDK）走
 * <b>真实 MCP 协议</b>的 Streamable HTTP，指向 127.0.0.1:8200（FR-EXT-002，不自造伪协议）。</p>
 *
 * <p>职责：</p>
 * <ul>
 *   <li>连接时读取工具清单，按白名单 {@code app.mcp.allowed-tools} 过滤后落 {@code run_event}
 *       （远端新增工具不自动开放）；</li>
 *   <li>固定业务工具名 → 远端映射（F4 固化），出站最小化（仅脱敏查询词/法规名/条号，绝不携带合同全文）；</li>
 *   <li>返回结构化为 {@code legal_reference} 记录（provider=SIMULATED、verification_status=UNVERIFIED，
 *       效力状态保留来源、无法核实=UNKNOWN）；</li>
 *   <li>错误分类枚举 MCP_AUTH / MCP_RATE_LIMIT / MCP_TIMEOUT / MCP_SCHEMA_CHANGED / MCP_NO_CONTENT
 *       / MCP_UNAVAILABLE，如实落 {@code external_call} + {@code supplement_attempt}；</li>
 *   <li><b>MCP 不可用不阻塞本地问答</b>：补查失败返回降级空结果（不抛异常），本地问答继续。</li>
 * </ul>
 *
 * <p>补查链（本地→MCP→官方网页顺序、搜索≤2/获取≤3 预算、manual_call_review）在阶段⑤ T5.3 闭环。</p>
 */
@Service
public class McpGatewayService {

    private static final String STAGE = "LEGAL_MCP";
    private static final String CALL_KIND = "LEGAL_MCP";
    private static final String PROVIDER = "SIMULATED";

    private final boolean enabled;
    private final String baseUrl;
    private final String endpoint;
    private final String token;
    private final Duration requestTimeout;
    private final Duration toolsCacheTtl;
    private final Set<String> allowedTools;

    private final RunRepository runRepository;
    private final ExternalCallRepository externalCallRepository;
    private final LegalReferenceRepository legalReferenceRepository;
    private final SupplementRepository supplementRepository;
    private final RequestFingerprint fingerprint;
    private final AgentStateMachine stateMachine;
    private final TransactionTemplate tx;

    private final JsonMapper mapper = Json.MAPPER;

    /** 惰性单例 MCP 客户端（Streamable HTTP 在首次 listTools/callTool 时才真正建连）。 */
    private volatile McpSyncClient client;

    /**
     * 白名单过滤后的远端工具名（带 TTL 的缓存；null 表示尚未读取）。
     *
     * <p>M10：永远缓存会在 MCP 侧工具变更后永久失联；刷新失败保留旧值，避免把
     * 「远端暂不可达」误判为「工具清单清空」。</p>
     */
    private volatile CachedTools cachedTools;

    /** 工具清单缓存值 + 载入时刻（System.nanoTime，单调时钟）。 */
    private record CachedTools(Set<String> tools, long loadedAtNanos) {}

    /** 已落 tools/list 证据的 run（进程内去重；run_event 落库本身持久）。 */
    private final Set<String> loggedRuns = ConcurrentHashMap.newKeySet();

    public McpGatewayService(
            @Value("${app.mcp.enabled:true}") boolean enabled,
            @Value("${app.mcp.base-url:http://127.0.0.1:8200}") String baseUrl,
            @Value("${app.mcp.endpoint:/mcp}") String endpoint,
            @Value("${app.mcp.token:}") String token,
            @Value("${app.mcp.request-timeout:5s}") Duration requestTimeout,
            @Value("${app.mcp.tools-cache-ttl:5m}") Duration toolsCacheTtl,
            @Value("${app.mcp.allowed-tools:search_legal_references,get_legal_reference}")
                    String allowedTools,
            RunRepository runRepository,
            ExternalCallRepository externalCallRepository,
            LegalReferenceRepository legalReferenceRepository,
            SupplementRepository supplementRepository,
            RequestFingerprint fingerprint,
            AgentStateMachine stateMachine,
            PlatformTransactionManager transactionManager) {
        this.enabled = enabled;
        this.baseUrl = baseUrl;
        this.endpoint = endpoint;
        this.token = token;
        this.requestTimeout = requestTimeout;
        this.toolsCacheTtl = toolsCacheTtl;
        this.allowedTools = parseAllowedTools(allowedTools);
        this.runRepository = runRepository;
        this.externalCallRepository = externalCallRepository;
        this.legalReferenceRepository = legalReferenceRepository;
        this.supplementRepository = supplementRepository;
        this.fingerprint = fingerprint;
        this.stateMachine = stateMachine;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** {@code search_legal_references(query, filters)}：按关键词检索公开法规条文摘录。 */
    public Map<String, Object> searchLegalReferences(String runId, Map<String, Object> arguments) {
        Map<String, Object> outbound = new LinkedHashMap<>();
        outbound.put("query", strArg(arguments, "query", ""));
        Object filters = arguments == null ? null : arguments.get("filters");
        if (filters != null) {
            outbound.put("filters", filters);
        }
        return invoke(runId, "search_legal_references", outbound, true);
    }

    /** {@code get_legal_reference(ref_id)}：读取单条条文全文。 */
    public Map<String, Object> getLegalReference(String runId, Map<String, Object> arguments) {
        String refId = strArg(arguments, "ref_id", null);
        if (refId == null || refId.isBlank()) {
            return degradedReference("FAILED", ErrorCode.MCP_UNAVAILABLE.code(), "缺少参数 ref_id");
        }
        Map<String, Object> outbound = new LinkedHashMap<>();
        outbound.put("ref_id", refId);
        return invoke(runId, "get_legal_reference", outbound, false);
    }

    /**
     * 统一调用：白名单 → 建连（tools/list 落证）→ external_call/supplement_attempt 落库 →
     * 远端调用 → 结构化为 legal_reference（或降级空结果）。
     */
    private Map<String, Object> invoke(String runId, String toolName,
            Map<String, Object> outbound, boolean isSearch) {
        if (!enabled) {
            return isSearch ? degradedSearch("DISABLED", null, "法律 MCP 未启用")
                    : degradedReference("DISABLED", null, "法律 MCP 未启用");
        }
        if (!allowedTools.contains(toolName)) {
            return isSearch ? degradedSearch("FAILED", ErrorCode.TOOL_DISABLED.code(), "工具不在 MCP 白名单")
                    : degradedReference("FAILED", ErrorCode.TOOL_DISABLED.code(), "工具不在 MCP 白名单");
        }

        String requestSha = fingerprint.fingerprint(outbound);
        String requestSummary = fingerprint.canonicalize(outbound);
        int searchCount = isSearch ? 1 : 0;
        int fetchCount = isSearch ? 0 : 1;
        String attemptId = UUID.randomUUID().toString();

        long callId;
        try {
            callId = reserveAttempt(runId, toolName, requestSha, requestSummary, attemptId,
                    isSearch, searchCount, fetchCount);
        } catch (ConflictException e) {
            if (e.errorCode() == ErrorCode.LIMIT_EXCEEDED) {
                return isSearch ? degradedSearch("SKIPPED", ErrorCode.LIMIT_EXCEEDED.code(), e.getMessage())
                        : degradedReference("SKIPPED", ErrorCode.LIMIT_EXCEEDED.code(), e.getMessage());
            }
            throw e;
        }

        McpSchema.CallToolResult result;
        try {
            result = callRemoteTool(runId, toolName, outbound);
        } catch (RuntimeException e) {
            return handleRemoteFailure(callId, attemptId, runId, toolName, isSearch, e);
        }
        return parseResult(callId, attemptId, runId, toolName, isSearch, result);
    }

    /** ① 事务：补查计数预算（≤2 搜索/≤3 获取）→ attempt STARTED + external_call RESERVED→SENDING。 */
    private long reserveAttempt(String runId, String toolName, String requestSha,
            String requestSummary, String attemptId, boolean isSearch,
            int searchCount, int fetchCount) {
        return tx.execute(status -> {
            boolean counted = isSearch
                    ? runRepository.tryIncrementMcpSearch(runId)
                    : runRepository.tryIncrementMcpFetch(runId);
            if (!counted) {
                throw new ConflictException(ErrorCode.LIMIT_EXCEEDED,
                        isSearch ? "补查搜索次数已达上限" : "补查获取次数已达上限");
            }
            int attemptNo = supplementRepository.nextAttemptNo(runId, STAGE);
            supplementRepository.insertStarted(attemptId, runId, STAGE, attemptNo, searchCount, fetchCount);
            int stepNo = externalCallRepository.nextStepNo(runId);
            long id = externalCallRepository.insertReserved(runId, stepNo, CALL_KIND, PROVIDER,
                    toolName, attemptId, requestSha, requestSummary);
            externalCallRepository.markSending(id);
            return id;
        });
    }

    /** ② 远端调用异常：超时按 UNCERTAIN 待人工核对，其余按失败落库并降级返回。 */
    private Map<String, Object> handleRemoteFailure(long callId, String attemptId, String runId,
            String toolName, boolean isSearch, RuntimeException e) {
        ErrorCode code = classify(e);
        if (code == ErrorCode.MCP_TIMEOUT) {
            // 发送结果不明：禁止自动重发，UNCERTAIN + run PENDING 待人工核对
            markUncertain(callId, runId, toolName, code, e.getMessage());
            return isSearch ? degradedSearch("UNCERTAIN", code.code(), e.getMessage())
                    : degradedReference("UNCERTAIN", code.code(), e.getMessage());
        }
        failAttempt(callId, attemptId, runId, toolName, code, e.getMessage());
        return isSearch ? degradedSearch("FAILED", code.code(), e.getMessage())
                : degradedReference("FAILED", code.code(), e.getMessage());
    }

    /** ③ 结果解析：isError 区分故障（限流）与正常空结果（条文不存在）。 */
    private Map<String, Object> parseResult(long callId, String attemptId, String runId,
            String toolName, boolean isSearch, McpSchema.CallToolResult result) {
        String text = firstText(result);
        if (Boolean.TRUE.equals(result.isError())) {
            return handleErrorResult(callId, attemptId, runId, toolName, text, isSearch);
        }
        JsonNode node = parseJson(text);
        if (node == null) {
            // 响应不是 JSON：字段变化/结构漂移
            failAttempt(callId, attemptId, runId, toolName, ErrorCode.MCP_SCHEMA_CHANGED,
                    "MCP 响应非 JSON：" + abbreviate(text));
            return isSearch ? degradedSearch("FAILED", ErrorCode.MCP_SCHEMA_CHANGED.code(), "MCP 响应非 JSON")
                    : degradedReference("FAILED", ErrorCode.MCP_SCHEMA_CHANGED.code(), "MCP 响应非 JSON");
        }
        return isSearch ? handleSearch(callId, attemptId, runId, node)
                : handleFetch(callId, attemptId, runId, node);
    }

    /** 错误结果：限流(429)为故障；条文不存在为正常空结果。 */
    private Map<String, Object> handleErrorResult(long callId, String attemptId, String runId,
            String toolName, String errText, boolean isSearch) {
        if (isNotFound(errText)) {
            // 正常空结果：外部调用成功、补查 SUCCEEDED，无资料
            String payload = "{\"notFound\":true}";
            succeedAttempt(callId, attemptId, runId, toolName, payload, "条文不存在，空结果");
            return isSearch ? degradedSearch("SUCCEEDED", null, "条文不存在")
                    : degradedReference("SUCCEEDED", null, "条文不存在");
        }
        ErrorCode code = classifyErrorText(errText);
        failAttempt(callId, attemptId, runId, toolName, code, errText);
        return isSearch ? degradedSearch("FAILED", code.code(), errText)
                : degradedReference("FAILED", code.code(), errText);
    }

    /** 检索成功：结构化为命中清单（仅 snippet，不落 full-content legal_reference）。 */
    private Map<String, Object> handleSearch(long callId, String attemptId, String runId, JsonNode node) {
        JsonNode results = node.get("results");
        if (results == null || !results.isArray()) {
            if (node.get("items") != null) {
                failAttempt(callId, attemptId, runId, "search_legal_references",
                        ErrorCode.MCP_SCHEMA_CHANGED, "字段漂移：results→items");
                return degradedSearch("FAILED", ErrorCode.MCP_SCHEMA_CHANGED.code(), "字段漂移：results→items");
            }
            failAttempt(callId, attemptId, runId, "search_legal_references",
                    ErrorCode.MCP_SCHEMA_CHANGED, "缺少 results 字段");
            return degradedSearch("FAILED", ErrorCode.MCP_SCHEMA_CHANGED.code(), "缺少 results 字段");
        }

        List<Map<String, Object>> hits = new ArrayList<>();
        for (JsonNode r : results) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("refId", text(r, "ref_id"));
            h.put("title", text(r, "title"));
            h.put("articleNo", text(r, "article_no"));
            h.put("effectStatus", text(r, "effect_status"));
            h.put("snippet", text(r, "snippet"));
            hits.add(h);
        }

        String summary = writeJson(Map.of("hitCount", hits.size()));
        succeedAttempt(callId, attemptId, runId, "search_legal_references", node.toString(),
                "检索命中 " + hits.size() + " 条");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("results", hits);
        result.put("supplement", supplementMeta("SUCCEEDED", null, null));
        return result;
    }

    /** 全文读取成功：结构化为 legal_reference（provider=SIMULATED）并落库。 */
    private Map<String, Object> handleFetch(long callId, String attemptId, String runId, JsonNode node) {
        // no_content：content 为空；schema_changed：content→body 漂移
        String content = text(node, "content");
        if (node.has("content") && (content == null || content.isEmpty())) {
            failAttempt(callId, attemptId, runId, "get_legal_reference",
                    ErrorCode.MCP_NO_CONTENT, "响应缺正文（content 为空）");
            return degradedReference("FAILED", ErrorCode.MCP_NO_CONTENT.code(), "响应缺正文");
        }
        if (!node.has("content")) {
            if (node.has("body")) {
                failAttempt(callId, attemptId, runId, "get_legal_reference",
                        ErrorCode.MCP_SCHEMA_CHANGED, "字段漂移：content→body");
                return degradedReference("FAILED", ErrorCode.MCP_SCHEMA_CHANGED.code(), "字段漂移：content→body");
            }
            failAttempt(callId, attemptId, runId, "get_legal_reference",
                    ErrorCode.MCP_SCHEMA_CHANGED, "缺少 content 字段");
            return degradedReference("FAILED", ErrorCode.MCP_SCHEMA_CHANGED.code(), "缺少 content 字段");
        }

        String refId = text(node, "ref_id");
        String title = text(node, "title");
        String articleNo = text(node, "article_no");
        String issuer = text(node, "issuer");
        LocalDate issueDate = parseDate(text(node, "issue_date"));
        LocalDate effectiveDate = parseDate(text(node, "effective_date"));
        String effectStatusSource = text(node, "effect_status_source");
        String effectStatus = normalizeEffectStatus(text(node, "effect_status"), effectStatusSource);
        String contentSha = content == null ? null : fingerprint.sha256Hex(content);

        // ③ 事务：external_call DONE + legal_reference 落库 + supplement SUCCEEDED
        tx.executeWithoutResult(status -> {
            legalReferenceRepository.insert(UUID.randomUUID().toString(), PROVIDER, refId, title,
                    articleNo, issuer, issueDate, effectiveDate, effectStatus, effectStatusSource,
                    null, content, contentSha, callId, attemptId);
            externalCallRepository.markDone(callId, node.toString(), fingerprint.sha256Hex(node.toString()),
                    "{}", null, 0L, "CNY", true, null, null);
            supplementRepository.finish(attemptId, "SUCCEEDED", "读取条文 " + refId, null);
        });

        runRepository.recordRunEvent(runId, "TOOL_CALL", "get_legal_reference", "OK",
                "法律 MCP 补查成功：" + refId, null);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("refId", refId);
        result.put("title", title);
        result.put("articleNo", articleNo);
        result.put("issuer", issuer);
        result.put("issueDate", issueDate == null ? null : issueDate.toString());
        result.put("effectiveDate", effectiveDate == null ? null : effectiveDate.toString());
        result.put("effectStatus", effectStatus);
        result.put("effectStatusSource", effectStatusSource);
        result.put("content", content);
        result.put("provider", PROVIDER);
        result.put("verificationStatus", "UNVERIFIED");
        result.put("supplement", supplementMeta("SUCCEEDED", null, null));
        return result;
    }

    /** 成功结算：external_call DONE + supplement SUCCEEDED + run_event OK。 */
    private void succeedAttempt(long callId, String attemptId, String runId, String toolName,
            String payload, String summary) {
        tx.executeWithoutResult(status -> {
            externalCallRepository.markDone(callId, payload, fingerprint.sha256Hex(payload), "{}",
                    null, 0L, "CNY", true, null, null);
            supplementRepository.finish(attemptId, "SUCCEEDED", summary, null);
        });
        runRepository.recordRunEvent(runId, "TOOL_CALL", toolName, "OK",
                "法律 MCP 补查成功：" + summary, null);
    }

    /** 失败结算：external_call FAILED + supplement FAILED + run_event ERROR（不抛，本地问答继续）。 */
    private void failAttempt(long callId, String attemptId, String runId, String toolName,
            ErrorCode code, String message) {
        if (code == ErrorCode.MCP_SCHEMA_CHANGED) {
            // 字段漂移往往伴随工具清单变化：清缓存，下次调用重新 tools/list
            invalidateRemoteTools();
        }
        tx.executeWithoutResult(status -> {
            externalCallRepository.markFailed(callId, code.code(), abbreviate(message));
            supplementRepository.finish(attemptId, "FAILED", null, code.code() + ": " + abbreviate(message));
        });
        runRepository.recordRunEvent(runId, "TOOL_CALL", toolName, "ERROR",
                "法律 MCP 补查失败：" + code.code(), null);
    }

    /**
     * 发送结果不明结算（T5.3）：external_call UNCERTAIN（保持预算预留、supplement 保持 STARTED）
     * + run RUNNING→PENDING 待人工核对，禁止自动重发。
     */
    private void markUncertain(long callId, String runId, String toolName,
            ErrorCode code, String message) {
        // supplement_attempt 保持 STARTED，待人工核对后再定 SUCCEEDED/FAILED
        tx.executeWithoutResult(status -> {
            externalCallRepository.markUncertain(callId, code.code(), abbreviate(message));
            stateMachine.transition(runId, AgentStateMachine.RunStatus.RUNNING,
                    AgentStateMachine.RunStatus.PENDING, "MCP 调用发送结果不明，需人工核对");
        });
        runRepository.recordRunEvent(runId, "TOOL_CALL", toolName, "ERROR",
                "法律 MCP 补查发送结果不明：" + code.code(), null);
    }

    /** 惰性建连 + 白名单过滤 + tools/list 落证（每 run 一次）。 */
    private McpSyncClient ensureConnected(String runId) {
        McpSyncClient c = ensureClient();
        Set<String> tools = ensureRemoteTools(c);
        if (loggedRuns.add(runId)) {
            String toolsJson = writeJson(Map.of("tools", tools));
            runRepository.recordRunEvent(runId, "SYSTEM", null, "INFO",
                    "法律 MCP 已连接，工具清单（白名单过滤后）", toolsJson);
        }
        return c;
    }

    private McpSyncClient ensureClient() {
        McpSyncClient c = client;
        if (c == null) {
            synchronized (this) {
                c = client;
                if (c == null) {
                    HttpRequest.Builder reqBuilder = HttpRequest.newBuilder();
                    if (token != null && !token.isBlank()) {
                        reqBuilder.header("Authorization", "Bearer " + token);
                    }
                    HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport
                            .builder(baseUrl)
                            .endpoint(endpoint)
                            .requestBuilder(reqBuilder)
                            .connectTimeout(requestTimeout)
                            .build();
                    c = McpClient.sync(transport)
                            .requestTimeout(requestTimeout)
                            .build();
                    client = c;
                }
            }
        }
        return c;
    }

    /**
     * 建连 + 调用（synchronized：SDK 客户端非线程安全；调用方本就串行执行工具）。
     * tools/list 由 {@link #ensureRemoteTools} 按 TTL 缓存，这里不重复拉取。
     */
    private McpSchema.CallToolResult callRemoteTool(String runId, String toolName,
            Map<String, Object> outbound) {
        synchronized (this) {
            McpSyncClient c = ensureConnected(runId);
            return c.callTool(new McpSchema.CallToolRequest(toolName, outbound));
        }
    }

    /** 工具清单：TTL 内直接复用；过期后刷新，刷新失败保留旧值（远端暂不可达不清空清单）。 */
    private Set<String> ensureRemoteTools(McpSyncClient c) {
        CachedTools cached = cachedTools;
        if (cached != null && !cacheExpired(cached)) {
            return cached.tools();
        }
        synchronized (this) {
            cached = cachedTools;
            if (cached != null && !cacheExpired(cached)) {
                return cached.tools();
            }
            try {
                Set<String> tools = c.listTools().tools().stream()
                        .map(McpSchema.Tool::name)
                        .filter(allowedTools::contains)
                        .collect(Collectors.toUnmodifiableSet());
                cachedTools = new CachedTools(tools, System.nanoTime());
                return tools;
            } catch (RuntimeException e) {
                if (cached != null) {
                    return cached.tools();
                }
                throw e;
            }
        }
    }

    private boolean cacheExpired(CachedTools cached) {
        return System.nanoTime() - cached.loadedAtNanos() >= toolsCacheTtl.toNanos();
    }

    /** 收到 MCP_SCHEMA_CHANGED 时清空工具清单缓存，下次调用重新拉取。 */
    private void invalidateRemoteTools() {
        synchronized (this) {
            cachedTools = null;
        }
    }

    private Map<String, Object> degradedSearch(String status, String code, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("results", List.of());
        result.put("supplement", supplementMeta(status, code, message));
        return result;
    }

    private Map<String, Object> degradedReference(String status, String code, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("supplement", supplementMeta(status, code, message));
        return result;
    }

    private static Map<String, Object> supplementMeta(String status, String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", status);
        m.put("errorCode", code);
        m.put("errorMessage", message);
        return m;
    }

    // ── 解析 / 分类辅助 ──────────────────────────────────────────────

    private JsonNode parseJson(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(text);
        } catch (JacksonException e) {
            return null;
        }
    }

    private static String firstText(McpSchema.CallToolResult result) {
        if (result.content() == null) {
            return null;
        }
        for (McpSchema.Content c : result.content()) {
            if (c instanceof McpSchema.TextContent tc) {
                return tc.text();
            }
        }
        return null;
    }

    private static boolean isNotFound(String errText) {
        if (errText == null) {
            return false;
        }
        String m = errText.toLowerCase();
        return m.contains("未找到") || m.contains("not found") || m.contains("no such");
    }

    /** isError 结果文本 → 错误码（限流/鉴权/其他）。 */
    private static ErrorCode classifyErrorText(String errText) {
        if (errText == null) {
            return ErrorCode.MCP_UNAVAILABLE;
        }
        String m = errText.toLowerCase();
        if (m.contains("429") || m.contains("rate limit")) {
            return ErrorCode.MCP_RATE_LIMIT;
        }
        if (m.contains("401") || m.contains("403") || m.contains("unauthorized") || m.contains("forbidden")) {
            return ErrorCode.MCP_AUTH;
        }
        return ErrorCode.MCP_UNAVAILABLE;
    }

    /** 异常 → 错误码（沿 cause 链识别鉴权/超时/连接失败，再按消息兜底）。 */
    private static ErrorCode classify(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof McpHttpClientTransportAuthorizationException) {
                return ErrorCode.MCP_AUTH;
            }
            if (c instanceof java.util.concurrent.TimeoutException
                    || c instanceof java.net.http.HttpTimeoutException) {
                return ErrorCode.MCP_TIMEOUT;
            }
            if (c instanceof java.net.ConnectException) {
                return ErrorCode.MCP_UNAVAILABLE;
            }
        }
        String msg = t.getMessage();
        if (msg != null) {
            String m = msg.toLowerCase();
            if (m.contains("401") || m.contains("403") || m.contains("unauthorized") || m.contains("forbidden")) {
                return ErrorCode.MCP_AUTH;
            }
            if (m.contains("429") || m.contains("rate limit")) {
                return ErrorCode.MCP_RATE_LIMIT;
            }
            if (m.contains("timeout") || m.contains("timed out")) {
                return ErrorCode.MCP_TIMEOUT;
            }
            if (m.contains("connection refused") || m.contains("connect exception")) {
                return ErrorCode.MCP_UNAVAILABLE;
            }
        }
        return ErrorCode.MCP_UNAVAILABLE;
    }

    private static String strArg(Map<String, Object> arguments, String key, String def) {
        Object v = arguments == null ? null : arguments.get(key);
        String s = v == null ? null : v.toString();
        return s == null ? def : s;
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    /** 效力状态保留来源；来源缺失或状态不在枚举内无法核实 → UNKNOWN。 */
    private static String normalizeEffectStatus(String raw, String source) {
        boolean hasSource = source != null && !source.isBlank();
        String s = (raw == null || raw.isBlank()) ? "UNKNOWN" : raw;
        if (!(s.equals("IN_FORCE") || s.equals("REPEALED") || s.equals("UNKNOWN"))) {
            s = "UNKNOWN";
        }
        return hasSource ? s : "UNKNOWN";
    }

    private static LocalDate parseDate(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String abbreviate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 500 ? s : s.substring(0, 500);
    }

    private String writeJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException e) {
            return "{}";
        }
    }

    private static Set<String> parseAllowedTools(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        return java.util.Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }
}
