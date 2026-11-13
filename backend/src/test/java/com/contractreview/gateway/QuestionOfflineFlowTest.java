package com.contractreview.gateway;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.RetrieveHit;
import com.contractreview.python.PythonClient.RetrieveResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 离线问答流程集成测试（M1-1）。
 *
 * <p>验证问答离线夹具绑定与两步脚本：QUESTION 运行不再因 contractVersionId=null 失败，
 * 而是按「问题摘要 + KB 版本 + 合同版本范围」命中问答夹具，经正常工具链
 * （search_contract_history → submit_answer）产生 ANSWERED / INSUFFICIENT / NEEDS_INFO，
 * 非绑定样本返回 SAMPLE_NOT_BOUND。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class QuestionOfflineFlowTest {

    private static final String VERSION_ID = "11111111-0000-4000-8000-000000000001";
    private static final String CONTRACT_ID = "11111111-0000-4000-8000-000000000002";
    private static final String BLOCK_TEXT = "付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。";
    private static final String BOOTSTRAP_KB = "cccccccc-0000-4000-8000-000000000001";
    private static final String OFFLINE_DUMMY = "aaaaaaaa-0000-4000-8000-000000000001";

    private static final String Q_ANSWERED = "付款期限是什么？";
    private static final String Q_INSUFFICIENT = "合同约定了哪些知识产权许可方式？";
    private static final String Q_NEEDS_INFO = "合同签订时适用的增值税税率是多少？";
    private static final String DEV01_CONTENT_SHA =
            "8e425ad8a6fcb1170b7342fe001e88fd2b3724090b942b8a241faf07eaf288ad";
    /** 接受 rev-payment-1 后生成的新版本文本摘要（决定脚本确定性输出）。 */
    private static final String DEV01_REVISED_SHA =
            "1cbef5e4f2ca93f42a6dd16fef9368d379e39e69a44bcac5b0f59431a976f215";

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.26")
            .withDatabaseName("contract_review")
            .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl()
                + "?useUnicode=true&characterEncoding=utf8&connectionTimeZone=UTC"
                + "&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&useSSL=false");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.flyway.baseline-on-migrate", () -> "false");
        registry.add("spring.flyway.baseline-version", () -> "0");
    }

    @Autowired ModelGatewayService modelGatewayService;
    @Autowired ToolGatewayService toolGatewayService;
    @Autowired JdbcClient db;

    @MockitoBean PythonClient pythonClient;

    private final JsonMapper mapper = JsonMapper.builder().build();

    @BeforeEach
    void seed() {
        db.sql("""
                INSERT INTO contract (id, title, contract_type, status)
                VALUES (:id, 'dev-01.docx', '技术服务合同', 'ACTIVE')
                """).param("id", CONTRACT_ID).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version)
                VALUES (:id, :cid, 1, 'FILE', 'DOCX', :text, :sha, :count, 'docx-parser', 'v1', 'v1')
                """)
                .param("id", VERSION_ID).param("cid", CONTRACT_ID).param("text", BLOCK_TEXT)
                .param("sha", "f".repeat(64)).param("count", BLOCK_TEXT.length()).update();
        db.sql("""
                INSERT INTO contract_block
                    (id, contract_version_id, block_id, seq_no, block_type, text, char_count,
                     locator_type, docx_paragraph_no, locator_json)
                VALUES (:id, :vid, 'p0003', 3, 'PARAGRAPH', :text, :count, 'DOCX_BODY', 3, JSON_OBJECT())
                """)
                .param("id", UUID.randomUUID().toString()).param("vid", VERSION_ID)
                .param("text", BLOCK_TEXT).param("count", BLOCK_TEXT.length()).update();

        // Python 快校验回显（离线测试无 Python 服务）
        when(pythonClient.validateAnswer(any())).thenAnswer(inv -> mapper.valueToTree(inv.getArgument(0)));
        // 仅「付款」相关查询命中合同块，其余查询无命中（INSUFFICIENT / NEEDS_INFO 路径）
        when(pythonClient.retrieve(anyString(), anyString(), any(), anyList(), anyInt())).thenAnswer(inv -> {
            String query = inv.getArgument(0);
            if (query != null && query.contains("付款")) {
                return new RetrieveResponse(List.of(new RetrieveHit(VERSION_ID + ":p0003", 0.9)), false);
            }
            return new RetrieveResponse(List.of(), false);
        });
    }

    @Test
    void 离线问答三种业务结果经工具链落库() {
        String answered = runQuestion(Q_ANSWERED);
        assertThat(businessStatus(answered)).isEqualTo("ANSWERED");
        assertThat(citationCount(answered)).isEqualTo(1);

        String insufficient = runQuestion(Q_INSUFFICIENT);
        assertThat(businessStatus(insufficient)).isEqualTo("INSUFFICIENT");
        assertThat(citationCount(insufficient)).isZero();

        String needsInfo = runQuestion(Q_NEEDS_INFO);
        assertThat(businessStatus(needsInfo)).isEqualTo("NEEDS_INFO");
        assertThat(citationCount(needsInfo)).isZero();
    }

    @Test
    void 非绑定问答样本被拒() {
        String runId = seedQuestionRun("一个不在绑定夹具里的问题？");
        assertThatThrownBy(() -> modelGatewayService.call(runId, 1,
                questionMessages("一个不在绑定夹具里的问题？"), questionTools()))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.SAMPLE_NOT_BOUND));
    }

    @Test
    void 内容摘要绑定命中重导入样本问答() {
        // 模拟 UI 重新导入 dev-01：版本 ID 随机，但内容摘要与绑定夹具一致
        for (String sha : List.of(DEV01_CONTENT_SHA, DEV01_REVISED_SHA)) {
            String versionId = UUID.randomUUID().toString();
            seedVersion(UUID.randomUUID().toString(), versionId, sha);
            String runId = seedQuestionRunFor(Q_ANSWERED, versionId);

            Map<String, Object> r1 = modelGatewayService.call(runId, 1, questionMessages(Q_ANSWERED), questionTools());
            assertThat(toolName(r1)).isEqualTo("search_contract_history");
        }
    }

    @Test
    void 内容摘要未绑定问答被拒() {
        String versionId = UUID.randomUUID().toString();
        seedVersion(UUID.randomUUID().toString(), versionId, "e".repeat(64));
        String runId = seedQuestionRunFor(Q_ANSWERED, versionId);

        assertThatThrownBy(() -> modelGatewayService.call(runId, 1,
                questionMessages(Q_ANSWERED), questionTools()))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.SAMPLE_NOT_BOUND));
    }

    @Test
    void 内容摘要绑定不受知识库版本影响() {
        // 夹具答案仅由合同内容派生：用户激活新知识库后，导入 dev-01 问答仍可命中
        String otherKb = "dddddddd-0000-4000-8000-000000000001";
        // 仅需外键行存在，状态用 DRAFT（uk_kbv_single_active 保证至多一个 ACTIVE）
        db.sql("""
                INSERT INTO knowledge_base_version
                    (id, version_label, status, embedding_model, embedding_model_version,
                     chunk_config, retrieval_config)
                VALUES (:id, 'kb-alt', 'DRAFT', 'BAAI/bge-small-zh-v1.5', 'bge-small-zh-v1.5', '{}', '{}')
                """).param("id", otherKb).update();
        String versionId = UUID.randomUUID().toString();
        seedVersion(UUID.randomUUID().toString(), versionId, DEV01_CONTENT_SHA);
        String runId = seedQuestionRunFor(Q_ANSWERED, versionId, otherKb);

        Map<String, Object> r1 = modelGatewayService.call(runId, 1, questionMessages(Q_ANSWERED), questionTools());
        assertThat(toolName(r1)).isEqualTo("search_contract_history");
    }

    /** 播种指定内容摘要的合同版本（复用 dev-01 正文块）。 */
    private void seedVersion(String contractId, String versionId, String contentSha) {
        db.sql("""
                INSERT INTO contract (id, title, contract_type, status)
                VALUES (:id, 'dev-01.docx', '技术服务合同', 'ACTIVE')
                """).param("id", contractId).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version)
                VALUES (:id, :cid, 1, 'FILE', 'DOCX', :text, :sha, :count, 'docx-parser', 'v1', 'v1')
                """)
                .param("id", versionId).param("cid", contractId).param("text", BLOCK_TEXT)
                .param("sha", contentSha).param("count", BLOCK_TEXT.length()).update();
        db.sql("""
                INSERT INTO contract_block
                    (id, contract_version_id, block_id, seq_no, block_type, text, char_count,
                     locator_type, docx_paragraph_no, locator_json)
                VALUES (:id, :vid, 'p0003', 3, 'PARAGRAPH', :text, :count, 'DOCX_BODY', 3, JSON_OBJECT())
                """)
                .param("id", UUID.randomUUID().toString()).param("vid", versionId)
                .param("text", BLOCK_TEXT).param("count", BLOCK_TEXT.length()).update();
    }

    /** 跑完整离线问答循环（model→tool→model→submit_answer），返回 runId。 */
    private String runQuestion(String questionText) {
        String runId = seedQuestionRun(questionText);
        List<Map<String, Object>> tools = questionTools();

        Map<String, Object> r1 = modelGatewayService.call(runId, 1, questionMessages(questionText), tools);
        assertThat(toolName(r1)).isEqualTo("search_contract_history");
        Map<String, Object> result1 = toolGatewayService.execute(runId, toolName(r1),
                parseJson(toolArguments(r1)));

        List<Map<String, Object>> msgs2 = new ArrayList<>(questionMessages(questionText));
        msgs2.add(assistantMessage(r1));
        msgs2.add(Map.of("role", "tool", "tool_call_id", "call_1", "content", toJson(result1)));

        Map<String, Object> r2 = modelGatewayService.call(runId, 2, msgs2, tools);
        assertThat(toolName(r2)).isEqualTo("submit_answer");
        toolGatewayService.execute(runId, toolName(r2), parseJson(toolArguments(r2)));
        return runId;
    }

    private String seedQuestionRun(String questionText) {
        return seedQuestionRunFor(questionText, VERSION_ID, BOOTSTRAP_KB);
    }

    private String seedQuestionRunFor(String questionText, String versionId) {
        return seedQuestionRunFor(questionText, versionId, BOOTSTRAP_KB);
    }

    private String seedQuestionRunFor(String questionText, String versionId, String kbVersionId) {
        String runId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, knowledge_base_version_id, model_profile_id,
                     model_identifier, query_date, request_sha256)
                VALUES (:id, 'QUESTION', 'RUNNING', 'OFFLINE', :kb, :model, 'offline-dummy', :date, :sha)
                """)
                .param("id", runId).param("kb", kbVersionId).param("model", OFFLINE_DUMMY)
                .param("date", LocalDate.now()).param("sha", "a".repeat(64)).update();
        db.sql("INSERT INTO question_task (run_id, question_text, scope_mode) VALUES (:id, :q, 'HISTORY_CONTRACTS')")
                .param("id", runId).param("q", questionText).update();
        db.sql("""
                INSERT INTO question_task_contract (run_id, contract_version_id, selection_kind, selection_order)
                VALUES (:id, :vid, 'HISTORY', 1)
                """).param("id", runId).param("vid", versionId).update();
        return runId;
    }

    private static List<Map<String, Object>> questionMessages(String questionText) {
        return List.of(
                Map.of("role", "system", "content", "你是合同知识问答助手"),
                Map.of("role", "user", "content", "{\"question\":\"" + questionText + "\"}"));
    }

    private static List<Map<String, Object>> questionTools() {
        return List.of(Map.of("type", "function", "function", Map.of("name", "search_contract_history")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> assistantMessage(Map<String, Object> response) {
        return (Map<String, Object>) response.get("message");
    }

    @SuppressWarnings("unchecked")
    private static String toolName(Map<String, Object> response) {
        Map<String, Object> message = (Map<String, Object>) response.get("message");
        List<Map<String, Object>> toolCalls = (List<Map<String, Object>>) message.get("tool_calls");
        Map<String, Object> function = (Map<String, Object>) toolCalls.get(0).get("function");
        return (String) function.get("name");
    }

    @SuppressWarnings("unchecked")
    private static String toolArguments(Map<String, Object> response) {
        Map<String, Object> message = (Map<String, Object>) response.get("message");
        List<Map<String, Object>> toolCalls = (List<Map<String, Object>>) message.get("tool_calls");
        Map<String, Object> function = (Map<String, Object>) toolCalls.get(0).get("function");
        return (String) function.get("arguments");
    }

    private Map<String, Object> parseJson(String json) {
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (JacksonException e) {
            throw new IllegalStateException("工具参数不是合法 JSON", e);
        }
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("工具结果序列化失败", e);
        }
    }

    private String businessStatus(String runId) {
        return db.sql("SELECT business_status FROM question_result WHERE run_id = :id")
                .param("id", runId).query(String.class).single();
    }

    private Integer citationCount(String runId) {
        return db.sql("""
                SELECT COUNT(*) FROM question_citation qc
                  JOIN question_result qr ON qr.id = qc.question_result_id
                 WHERE qr.run_id = :id
                """).param("id", runId).query(Integer.class).single();
    }
}
