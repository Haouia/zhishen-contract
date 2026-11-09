package com.contractreview.python;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.Json;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Python 内部服务客户端（Java → Python FastAPI，127.0.0.1:8100）。
 *
 * <p>无重试（retries=0）、连接/读取超时各 60s（可通过 {@code python-service.connect-timeout} /
 * {@code python-service.read-timeout} 覆盖）、携带 {@code INTERNAL_TOKEN} 鉴权。
 * 契约 F1（T2.4）：parse / export-docx / validate-review / agent start|resume|status / health。</p>
 */
@Component
public class PythonClient {

    /** Python {@code /internal/parse} 的解析结果（契约 F1 parse-response）。 */
    public record ParseResult(String name, String format, List<Block> blocks,
            String sha256, List<String> warnings) {}

    /** 解析结果中的文档块。 */
    public record Block(String id, String text, String source, Integer page) {}

    /** Python {@code /internal/parse-knowledge} 的知识解析结果（阶段③）。 */
    public record KnowledgeParseResult(String title, String content, String contentSha256,
            List<KnowledgeChunk> chunks) {}

    /** 知识切分草案块。 */
    public record KnowledgeChunk(String chunkId, String text, int charStart, int charEnd,
            String chunkType, String articleNo) {}

    /** Python {@code /internal/kb/build} 的索引构建结果（阶段③ T3.3 / M2-2 实际加载模型）。 */
    public record KbBuildResult(String collection, int chunkCount, boolean degraded,
            String modelName, String modelVersion) {}

    /** Python {@code /internal/kb/validate} 的抽样对账结果。 */
    public record KbValidateResult(String validationStatus, String details) {}

    /** Python {@code /internal/retrieve} 的检索命中（docId + RRF 分数，详情由 Java 反查 MySQL）。 */
    public record RetrieveHit(String docId, double score) {}

    /** Python {@code /internal/retrieve} 的响应：命中列表 + 索引/缓存降级标识。 */
    public record RetrieveResponse(List<RetrieveHit> hits, boolean degraded) {}

    private final RestClient restClient;
    private final String internalToken;
    private final JsonMapper mapper = Json.MAPPER;

    public PythonClient(
            @Value("${python-service.base-url:http://127.0.0.1:8100}") String baseUrl,
            @Value("${python-service.internal-token:}") String internalToken,
            @Value("${python-service.connect-timeout:60s}") Duration connectTimeout,
            @Value("${python-service.read-timeout:60s}") Duration readTimeout) {
        this.internalToken = internalToken;
        // Spring Boot 4.x 不再自动配置 RestClient.Builder，此处静态工厂手动构建。
        // 必须显式设置超时：默认 SimpleClientHttpRequestFactory 的 connect/read 为无限等待，
        // Python 服务挂起会永久占用 RunDispatcher 线程（agentStart 同步阻塞至终态）。
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }

    /**
     * 调用 Python {@code POST /internal/parse} 解析文件。
     *
     * <p>Python 错误响应统一为 {@code {code,message,details}}，透传为 {@link ConflictException}。</p>
     *
     * @param name       原始文件名（含后缀，决定 DOCX/PDF/TEXT 解析路径）
     * @param dataBase64 文件内容 Base64
     */
    public ParseResult parse(String name, String dataBase64) {
        return parse(name, dataBase64, "normal");
    }

    /** 严格规范化解析（导出回读比对专用：仅 NFC + CRLF→LF，不折叠空白、不丢空段）。 */
    public ParseResult parseStrict(String name, String dataBase64) {
        return parse(name, dataBase64, "strict");
    }

    private ParseResult parse(String name, String dataBase64, String normalize) {
        JsonNode body = restClient.post()
                .uri("/internal/parse")
                .headers(this::internalHeaders)
                .body(Map.of("name", name, "dataBase64", dataBase64, "normalize", normalize))
                .exchange((request, response) -> {
                    try {
                        JsonNode node = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(node);
                        }
                        return node;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "解析服务响应不是合法 JSON");
                    }
                });
        return toParseResult(body);
    }

    /**
     * 调用 Python {@code POST /internal/parse-knowledge} 解析知识资料并生成切分草案。
     *
     * @param sourceType 来源类型（LAW / ADMINISTRATIVE_REGULATION / ...），决定切分方式
     */
    public KnowledgeParseResult parseKnowledgeText(String title, String content, String sourceType) {
        JsonNode body = restClient.post()
                .uri("/internal/parse-knowledge")
                .headers(this::internalHeaders)
                .body(Map.of("title", title, "content", content, "sourceType", sourceType))
                .exchange((request, response) -> {
                    try {
                        JsonNode node = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(node);
                        }
                        return node;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "解析服务响应不是合法 JSON");
                    }
                });
        List<KnowledgeChunk> chunks = new ArrayList<>();
        for (JsonNode c : body.path("chunks")) {
            chunks.add(new KnowledgeChunk(
                    c.path("chunk_id").asText(),
                    c.path("text").asText(),
                    c.path("char_start").asInt(),
                    c.path("char_end").asInt(),
                    c.path("chunk_type").asText(),
                    c.path("article_no").isNull() ? null : c.path("article_no").asText()));
        }
        return new KnowledgeParseResult(
                body.path("title").asText(),
                body.path("content").asText(),
                body.path("content_sha256").asText(),
                chunks);
    }

    /**
     * 调用 Python {@code POST /internal/kb/build} 构建知识库版本索引。
     *
     * @param chunks 成员 chunk 列表（Java 从 knowledge_chunk 组装，Python 不直连 MySQL）
     */
    public KbBuildResult kbBuild(String kbVersionId, String versionLabel, String embeddingModel,
            String embeddingModelVersion, List<Map<String, Object>> chunks) {
        JsonNode body = restClient.post()
                .uri("/internal/kb/build")
                .headers(this::internalHeaders)
                .body(Map.of("kbVersionId", kbVersionId, "versionLabel", versionLabel,
                        "embeddingModel", embeddingModel, "embeddingModelVersion", embeddingModelVersion,
                        "chunks", chunks))
                .exchange((request, response) -> {
                    try {
                        JsonNode node = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(node);
                        }
                        return node;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "内部服务响应不是合法 JSON");
                    }
                });
        return new KbBuildResult(
                body.path("collection").asText(),
                body.path("chunkCount").asInt(),
                body.path("degraded").asBoolean(),
                body.path("modelName").asText(null),
                body.path("modelVersion").asText(null));
    }

    /** 调用 Python {@code POST /internal/contract/build} 构建合同版本索引（历史检索）。 */
    public KbBuildResult contractBuild(String versionId, List<Map<String, Object>> blocks) {
        JsonNode body = restClient.post()
                .uri("/internal/contract/build")
                .headers(this::internalHeaders)
                .body(Map.of("versionId", versionId, "blocks", blocks))
                .exchange((request, response) -> {
                    try {
                        JsonNode node = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(node);
                        }
                        return node;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "内部服务响应不是合法 JSON");
                    }
                });
        return new KbBuildResult(
                body.path("collection").asText(),
                body.path("chunkCount").asInt(),
                body.path("degraded").asBoolean(),
                body.path("modelName").asText(null),
                body.path("modelVersion").asText(null));
    }

    /** 调用 Python {@code POST /internal/kb/validate} 抽样自检索对账。 */
    public KbValidateResult kbValidate(String kbVersionId, String versionLabel,
            List<Map<String, Object>> sampleChunks) {
        JsonNode body = restClient.post()
                .uri("/internal/kb/validate")
                .headers(this::internalHeaders)
                .body(Map.of("kbVersionId", kbVersionId, "versionLabel", versionLabel,
                        "sampleChunks", sampleChunks))
                .exchange((request, response) -> {
                    try {
                        JsonNode node = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(node);
                        }
                        return node;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "内部服务响应不是合法 JSON");
                    }
                });
        return new KbValidateResult(
                body.path("validationStatus").asText(),
                body.path("details").toString());
    }

    /** 调用 Python {@code POST /internal/retrieve} 检索（F2）；degraded 标识索引/缓存回退。 */
    public RetrieveResponse retrieve(String query, String scope, String kbVersionLabel,
            List<String> contractVersionIds, int topK) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("scope", scope);
        body.put("kbVersionLabel", kbVersionLabel);
        body.put("contractVersionIds", contractVersionIds == null ? List.of() : contractVersionIds);
        body.put("topK", topK);
        JsonNode node = restClient.post()
                .uri("/internal/retrieve")
                .headers(this::internalHeaders)
                .body(body)
                .exchange((request, response) -> {
                    try {
                        JsonNode n = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(n);
                        }
                        return n;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "内部服务响应不是合法 JSON");
                    }
                });
        List<RetrieveHit> hits = new ArrayList<>();
        for (JsonNode h : node.path("hits")) {
            hits.add(new RetrieveHit(h.path("docId").asText(), h.path("score").asDouble()));
        }
        return new RetrieveResponse(hits, node.path("degraded").asBoolean(false));
    }

    private void internalHeaders(HttpHeaders headers) {
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        if (internalToken != null && !internalToken.isBlank()) {
            headers.setBearerAuth(internalToken);
        }
    }

    private ConflictException asConflict(JsonNode node) {
        String code = node.path("code").asText("PARSE_ERROR");
        String message = node.path("message").asText("文档解析失败");
        ErrorCode errorCode = ErrorCode.fromCode(code).orElse(ErrorCode.PARSE_ERROR);
        return new ConflictException(errorCode, message);
    }

    private ParseResult toParseResult(JsonNode node) {
        List<Block> blocks = new ArrayList<>();
        for (JsonNode b : node.path("blocks")) {
            blocks.add(new Block(
                    b.path("id").asText(),
                    b.path("text").asText(),
                    b.path("source").asText(),
                    b.path("page").isNull() ? null : b.path("page").asInt()));
        }
        List<String> warnings = new ArrayList<>();
        for (JsonNode w : node.path("warnings")) {
            warnings.add(w.asText());
        }
        return new ParseResult(
                node.path("name").asText(),
                node.path("format").asText(),
                blocks,
                node.path("sha256").asText(),
                warnings);
    }

    /** Python {@code /internal/agent/start|resume} 的终态结果（契约 F1）。 */
    public record AgentResult(String status, JsonNode report, String error) {}

    /** 调用 Python {@code GET /internal/health} 健康检查。 */
    public boolean health() {
        JsonNode body = restClient.get()
                .uri("/internal/health")
                .headers(this::internalHeaders)
                .exchange((request, response) -> {
                    try {
                        return mapper.readTree(response.getBody());
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "内部服务响应不是合法 JSON");
                    }
                });
        return "UP".equals(body.path("status").asText());
    }

    /** 调用 Python {@code POST /internal/export-docx} 导出 DOCX，返回 Base64 内容。 */
    public String exportDocx(String text) {
        JsonNode body = restClient.post()
                .uri("/internal/export-docx")
                .headers(this::internalHeaders)
                .body(Map.of("text", text))
                .exchange((request, response) -> {
                    try {
                        JsonNode node = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(node);
                        }
                        return node;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "导出服务响应不是合法 JSON");
                    }
                });
        return body.path("dataBase64").asText();
    }

    /** 调用 Python {@code POST /internal/validate-review}，返回校验后的 Review。 */
    public JsonNode validateReview(Map<String, Object> review, Map<String, Object> document,
            List<String> seen) {
        JsonNode body = restClient.post()
                .uri("/internal/validate-review")
                .headers(this::internalHeaders)
                .body(Map.of("review", review, "document", document, "seen", seen))
                .exchange((request, response) -> {
                    try {
                        JsonNode node = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(node);
                        }
                        return node;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "校验服务响应不是合法 JSON");
                    }
                });
        return body;
    }

    /** 调用 Python {@code POST /internal/validate-answer}，返回结构校验后的 Answer。 */
    public JsonNode validateAnswer(Map<String, Object> answer) {
        JsonNode body = restClient.post()
                .uri("/internal/validate-answer")
                .headers(this::internalHeaders)
                .body(Map.of("answer", answer))
                .exchange((request, response) -> {
                    try {
                        JsonNode node = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(node);
                        }
                        return node;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "校验服务响应不是合法 JSON");
                    }
                });
        return body;
    }

    /** 调用 Python {@code POST /internal/agent/start}（同步阻塞至终态，thread_id=runId 幂等）。 */
    public AgentResult agentStart(String runId) {
        return agentPost("/internal/agent/start", Map.of("runId", runId));
    }

    /** 调用 Python {@code POST /internal/agent/resume}（Command(resume=accepted) 排空 interrupt）。 */
    public AgentResult agentResume(String runId, List<String> accepted) {
        return agentPost("/internal/agent/resume", Map.of("runId", runId, "accepted", accepted));
    }

    /** 调用 Python {@code GET /internal/agent/status}，确认运行存在（业务状态在 MySQL）。 */
    public Map<String, Object> agentStatus(String runId) {
        JsonNode body = restClient.get()
                .uri(uriBuilder -> uriBuilder.path("/internal/agent/status")
                        .queryParam("run_id", runId).build())
                .headers(this::internalHeaders)
                .exchange((request, response) -> {
                    try {
                        JsonNode node = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(node);
                        }
                        return node;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "内部服务响应不是合法 JSON");
                    }
                });
        return mapper.convertValue(body, new TypeReference<>() {});
    }

    private AgentResult agentPost(String uri, Map<String, Object> body) {
        JsonNode node = restClient.post()
                .uri(uri)
                .headers(this::internalHeaders)
                .body(body)
                .exchange((request, response) -> {
                    try {
                        JsonNode n = mapper.readTree(response.getBody());
                        if (response.getStatusCode().isError()) {
                            throw asConflict(n);
                        }
                        return n;
                    } catch (JacksonException e) {
                        throw new ConflictException(ErrorCode.PARSE_ERROR, "内部服务响应不是合法 JSON");
                    }
                });
        String status = node.path("status").asText();
        JsonNode report = node.path("report").isNull() ? null : node.path("report");
        String error = node.path("error").isNull() ? null : node.path("error").asText();
        return new AgentResult(status, report, error);
    }
}
