package com.contractreview.gateway;

import com.contractreview.agent.AgentStateMachine;
import com.contractreview.agent.AgentStateMachine.RunStatus;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.mcp.McpGatewayService;
import com.contractreview.persistence.RunRepository;
import com.contractreview.python.PythonClient;
import com.contractreview.service.ReviewClauseLegalService;
import com.contractreview.service.ReviewService;
import com.contractreview.service.RunQueryService;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 工具网关集成测试（Testcontainers MySQL）：v1 四审查工具执行 + 授权拒绝 + 计数上限。
 */
@Testcontainers
@SpringBootTest
@Transactional
class ToolGatewayIntegrationTest {

    private static final String ACTIVE_RULE = "bbbbbbbb-0000-4000-8000-000000000001";
    private static final String BOOTSTRAP_KB = "cccccccc-0000-4000-8000-000000000001";
    private static final String OFFLINE_DUMMY = "aaaaaaaa-0000-4000-8000-000000000001";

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

    @Autowired ToolGatewayService toolGatewayService;
    @Autowired AgentStateMachine stateMachine;
    @Autowired ReviewClauseLegalService clauseLegal;
    @Autowired ReviewService reviewService;
    @Autowired RunQueryService runQueryService;
    @Autowired RunRepository runs;
    @Autowired JdbcClient db;

    /** Python 快校验在离线测试中由 mock 顶替（P0：无外部服务也能跑测试）。 */
    @MockitoBean PythonClient pythonClient;
    @MockitoBean McpGatewayService mcp;

    private final JsonMapper mapper = JsonMapper.builder().build();

    private String runId;
    private String versionId;

    @BeforeEach
    void seed() {
        when(pythonClient.validateReview(any(), any(), any()))
                .thenAnswer(inv -> mapper.valueToTree(inv.getArgument(0)));
        versionId = UUID.randomUUID().toString();
        String contractId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO contract (id, title, contract_type, status)
                VALUES (:id, 'dev-01.docx', '技术服务合同', 'ACTIVE')
                """).param("id", contractId).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version)
                VALUES (:id, :contractId, 1, 'FILE', 'DOCX', '付款条件：30 日内支付全部款项。', :sha, 20,
                        'docx-parser', 'v1', 'v1')
                """)
                .param("id", versionId).param("contractId", contractId)
                .param("sha", "f".repeat(64)).update();
        insertBlock("p0001", 1, "技术服务合同。", 1);
        insertBlock("p0003", 3, "付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。", 3);

        runId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, contract_version_id, knowledge_base_version_id,
                     review_rule_version_id, model_profile_id, model_identifier, query_date, request_sha256)
                VALUES (:id, 'REVIEW', 'RUNNING', 'OFFLINE', :versionId, :kb, :rule,
                        :model, 'offline-dummy', :queryDate, :sha)
                """)
                .param("id", runId).param("versionId", versionId).param("kb", BOOTSTRAP_KB)
                .param("rule", ACTIVE_RULE).param("model", OFFLINE_DUMMY)
                .param("queryDate", LocalDate.now()).param("sha", "a".repeat(64)).update();
    }

    private void insertBlock(String blockId, int seqNo, String text, int paragraphNo) {
        db.sql("""
                INSERT INTO contract_block
                    (id, contract_version_id, block_id, seq_no, block_type, text, char_count,
                     locator_type, docx_paragraph_no, locator_json)
                VALUES (:id, :versionId, :blockId, :seqNo, 'PARAGRAPH', :text, :count,
                        'DOCX_BODY', :paragraphNo, JSON_OBJECT())
                """)
                .param("id", UUID.randomUUID().toString()).param("versionId", versionId)
                .param("blockId", blockId).param("seqNo", seqNo).param("text", text)
                .param("count", text.length()).param("paragraphNo", paragraphNo).update();
    }

    @Test
    void readContractBlocks返回指定块() {
        Map<String, Object> result = toolGatewayService.execute(runId, "read_contract_blocks",
                Map.of("block_ids", List.of("p0001", "p0003")));
        @SuppressWarnings("unchecked")
        List<Map<?, ?>> blocks = (List<Map<?, ?>>) result.get("blocks");
        assertThat(blocks).hasSize(2);
        assertThat(blocks.get(0).get("id")).isEqualTo("p0001");
        assertThat(blocks.get(0).get("source")).isEqualTo("正文段落 1");
        assertThat(blocks.get(1).get("id")).isEqualTo("p0003");

        assertThat(stateMachine.transition(runId, RunStatus.RUNNING, RunStatus.AWAITING_APPROVAL,
                "等待审批")).isTrue();
        assertThat(runQueryService.listEvents(runId)).satisfiesExactly(
                tool -> assertThat(tool).containsEntry("eventType", "TOOL_CALL")
                        .containsEntry("toolName", "read_contract_blocks"),
                status -> assertThat(status).containsEntry("eventType", "RUN_STATUS")
                        .containsEntry("message", "RUNNING → AWAITING_APPROVAL · 等待审批"));
    }

    @Test
    void searchContract按字面关键词匹配() {
        Map<String, Object> result = toolGatewayService.execute(runId, "search_contract",
                Map.of("query", "付款"));
        @SuppressWarnings("unchecked")
        List<Map<?, ?>> blocks = (List<Map<?, ?>>) result.get("blocks");
        assertThat(blocks).hasSize(1);
        assertThat(blocks.get(0).get("id")).isEqualTo("p0003");
    }

    @Test
    void getReviewRules返回冻结规则() {
        Map<String, Object> result = toolGatewayService.execute(runId, "get_review_rules",
                Map.of("rule_ids", List.of("PAYMENT")));
        @SuppressWarnings("unchecked")
        List<Map<?, ?>> rules = (List<Map<?, ?>>) result.get("rules");
        assertThat(rules).hasSize(1);
        assertThat(rules.get(0).get("id")).isEqualTo("PAYMENT");
        assertThat(rules.get(0).get("name")).isEqualTo("付款条件");
    }

    @Test
    void submitReview原样回显() {
        // M1-7：NO_ISSUE 判定前须全文覆盖，先读取全部段落再提交
        toolGatewayService.execute(runId, "read_contract_blocks",
                Map.of("block_ids", List.of("p0001", "p0003")));
        Map<String, Object> review = Map.of("findings", List.of(
                finding("PAYMENT"), finding("DELIVERY"), finding("ACCEPTANCE"),
                finding("IP"), finding("LIABILITY")));
        assertThat(toolGatewayService.execute(runId, "submit_review", review)).isEqualTo(review);
    }

    @Test
    void 在线审查按条款保存法律资料并复用同一议题() {
        db.sql("UPDATE agent_run SET mode = 'LIVE' WHERE id = :id").param("id", runId).update();
        insertBlock("p0004", 4, "第一条 付款方式。按月转账。", 4);
        String continuation = "应提供付款凭证。";
        insertBlock("p0005", 5, continuation, 5);
        insertBlock("p0006", 6, "第二条 尾款结算。以书面清单为准。", 6);
        insertBlock("p0007", 7, "第三条 保密义务。双方保护商业秘密。", 7);
        insertBlock("p0008", 8, "第四条 违约责任。双方另行约定。", 8);
        toolGatewayService.execute(runId, "read_contract_blocks", Map.of("block_ids",
                List.of("p0001", "p0003", "p0004", "p0005", "p0006", "p0007", "p0008")));

        var report = Map.of("findings", List.of(
                        Map.of("rule_id", "PAYMENT", "status", "RISK", "explanation", "付款口径待明确",
                                "evidence", List.of(Map.of("block_id", "p0005", "quote", continuation))),
                        finding("DELIVERY"), finding("ACCEPTANCE"), finding("IP"), finding("LIABILITY")),
                "revisions", List.of(Map.of("id", "rev-payment", "rule_id", "PAYMENT", "operation", "replace",
                        "block_id", "p0005", "original", continuation, "replacement", "付款后提供转账记录。",
                        "reason", "明确凭证", "source_sha256", "f".repeat(64))),
                "clause_topics", Map.of("p0004", "PAYMENT", "p0006", "PAYMENT", "p0007", "任意原文"));
        assertThat(toolGatewayService.execute(runId, "submit_review", report)).doesNotContainKey("clause_topics");

        var sample = Map.of("title", "测试法规", "articleNo", "第一条", "snippet", "测试资料正文。",
                "sourceUrl", "https://example.test/law");
        var empty = Map.of("supplement", Map.of("status", "SUCCEEDED"), "results", List.of());
        when(mcp.searchReviewTopic(runId, "合同订立")).thenReturn(empty);
        when(mcp.searchReviewTopic(runId, "价款")).thenReturn(Map.of(
                "supplement", Map.of("status", "SUCCEEDED"), "results", List.of(sample)));
        when(mcp.searchReviewTopic(runId, "保密义务")).thenReturn(Map.of(
                "supplement", Map.of("status", "FAILED", "errorCode", "MCP_UNAVAILABLE"), "results", List.of()));

        assertThat(clauseLegal.lookupBeforeApproval(runId)).isTrue();
        assertThat(clauseLegal.lookupBeforeApproval(runId)).isTrue();
        JsonNode result = mapper.valueToTree(reviewService.getResult(runId));
        assertThat(result.at("/report/findings").size()).isEqualTo(5);
        assertThat(result.at("/revisions/0/anchorBlockId").asText()).isEqualTo("p0005");
        assertThat(result.at("/clauseLegal/clauses").size()).isEqualTo(5);
        assertThat(result.at("/clauseLegal/clauses/1/blockIds").toString()).isEqualTo("[\"p0004\",\"p0005\"]");
        assertThat(result.at("/clauseLegal/clauses/2/topic").asText()).isEqualTo("PAYMENT");
        assertThat(result.at("/clauseLegal/topics/PAYMENT/references/0/sourceUrl").asText())
                .isEqualTo("https://example.test/law");
        assertThat(result.at("/clauseLegal/topics/FORMATION/status").asText()).isEqualTo("NO_MATCH");
        assertThat(result.at("/clauseLegal/topics/CONFIDENTIALITY/status").asText()).isEqualTo("FAILED");
        assertThat(result.at("/clauseLegal/topics/LIABILITY/status").asText()).isEqualTo("SKIPPED");
        verify(mcp).searchReviewTopic(runId, "合同订立");
        verify(mcp).searchReviewTopic(runId, "价款");
        verify(mcp).searchReviewTopic(runId, "保密义务");
        verifyNoMoreInteractions(mcp);
    }

    @Test
    void 审查与问答使用各自搜索上限() {
        for (int i = 0; i < 16; i++) assertThat(runs.tryIncrementMcpSearch(runId)).isTrue();
        assertThat(runs.tryIncrementMcpSearch(runId)).isFalse();

        db.sql("UPDATE agent_run SET run_type = 'QUESTION', mcp_search_count = 0 WHERE id = :id")
                .param("id", runId).update();
        assertThat(runs.tryIncrementMcpSearch(runId)).isTrue();
        assertThat(runs.tryIncrementMcpSearch(runId)).isTrue();
        assertThat(runs.tryIncrementMcpSearch(runId)).isFalse();
    }

    private static Map<String, Object> finding(String ruleId) {
        return Map.of("rule_id", ruleId, "status", "NO_ISSUE", "explanation", "未发现问题",
                "evidence", List.of());
    }

    @Test
    void 未授权工具被拒() {
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "web_search", Map.of()))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.TOOL_NOT_ALLOWED));
    }

    @Test
    void 工具调用计数达到上限被拒() {
        for (int i = 0; i < 16; i++) {
            toolGatewayService.execute(runId, "get_review_rules", Map.of("rule_ids", List.of("PAYMENT")));
        }
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "get_review_rules",
                Map.of("rule_ids", List.of("PAYMENT"))))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.LIMIT_EXCEEDED));
    }
}
