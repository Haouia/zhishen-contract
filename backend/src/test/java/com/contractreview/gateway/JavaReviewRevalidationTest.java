package com.contractreview.gateway;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.python.PythonClient;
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
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Java 审查落库复验测试（M1-7）。
 *
 * <p>验证 Java 侧作为最终闸门补齐状态相关规则：MISSING 不得有证据、MISSING/NO_ISSUE 必须
 * 全文覆盖、NO_ISSUE 不得产生修改候选、证据块必须属于当前版本且已读覆盖。与 Python
 * validate_review 规则一致，防止伪造覆盖绕过校验。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class JavaReviewRevalidationTest {

    private static final String ACTIVE_RULE = "bbbbbbbb-0000-4000-8000-000000000001";
    private static final String BOOTSTRAP_KB = "cccccccc-0000-4000-8000-000000000001";
    private static final String OFFLINE_DUMMY = "aaaaaaaa-0000-4000-8000-000000000001";
    private static final String BLOCK_P1 = "技术服务合同。";
    private static final String BLOCK_P3 = "付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。";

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
    @Autowired JdbcClient db;

    @MockitoBean PythonClient pythonClient;

    private final JsonMapper mapper = JsonMapper.builder().build();

    private String runId;

    @BeforeEach
    void seed() {
        String versionId = UUID.randomUUID().toString();
        String contractId = UUID.randomUUID().toString();
        db.sql("INSERT INTO contract (id, title, contract_type, status) VALUES (:id, 'c.docx', '技术服务合同', 'ACTIVE')")
                .param("id", contractId).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version)
                VALUES (:id, :cid, 1, 'FILE', 'DOCX', :text, :sha, :count, 'docx-parser', 'v1', 'v1')
                """)
                .param("id", versionId).param("cid", contractId).param("text", BLOCK_P1 + "\n" + BLOCK_P3)
                .param("sha", "f".repeat(64)).param("count", 30).update();
        insertBlock(versionId, "p0001", 1, BLOCK_P1, 1);
        insertBlock(versionId, "p0003", 3, BLOCK_P3, 3);

        runId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, contract_version_id, knowledge_base_version_id,
                     review_rule_version_id, model_profile_id, model_identifier, query_date, request_sha256)
                VALUES (:id, 'REVIEW', 'RUNNING', 'OFFLINE', :vid, :kb, :rule, :model, 'offline-dummy', :date, :sha)
                """)
                .param("id", runId).param("vid", versionId).param("kb", BOOTSTRAP_KB)
                .param("rule", ACTIVE_RULE).param("model", OFFLINE_DUMMY)
                .param("date", LocalDate.now()).param("sha", "a".repeat(64)).update();

        when(pythonClient.validateReview(any(), any(), any()))
                .thenAnswer(inv -> mapper.valueToTree(inv.getArgument(0)));
    }

    private void insertBlock(String versionId, String blockId, int seqNo, String text, int paragraphNo) {
        db.sql("""
                INSERT INTO contract_block
                    (id, contract_version_id, block_id, seq_no, block_type, text, char_count,
                     locator_type, docx_paragraph_no, locator_json)
                VALUES (:id, :vid, :blockId, :seqNo, 'PARAGRAPH', :text, :count, 'DOCX_BODY', :para, JSON_OBJECT())
                """)
                .param("id", UUID.randomUUID().toString()).param("vid", versionId).param("blockId", blockId)
                .param("seqNo", seqNo).param("text", text).param("count", text.length())
                .param("para", paragraphNo).update();
    }

    @Test
    void MISSING带证据被拒() {
        readAll();
        Map<String, Object> review = review(List.of(
                finding("PAYMENT", "MISSING", List.of(evidence("p0001", "技术服务合同"))),
                finding("DELIVERY", "NO_ISSUE", List.of()),
                finding("ACCEPTANCE", "NO_ISSUE", List.of()),
                finding("IP", "NO_ISSUE", List.of()),
                finding("LIABILITY", "NO_ISSUE", List.of())));
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "submit_review", review))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("MISSING 不得伪造引用");
    }

    @Test
    void 未全文覆盖提交NO_ISSUE被拒() {
        // 不读取段落（seen 为空），提交全 NO_ISSUE
        Map<String, Object> review = review(List.of(
                finding("PAYMENT", "NO_ISSUE", List.of()),
                finding("DELIVERY", "NO_ISSUE", List.of()),
                finding("ACCEPTANCE", "NO_ISSUE", List.of()),
                finding("IP", "NO_ISSUE", List.of()),
                finding("LIABILITY", "NO_ISSUE", List.of())));
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "submit_review", review))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("必须全文覆盖");
    }

    @Test
    void NO_ISSUE带修改候选被拒() {
        readAll();
        Map<String, Object> review = review(List.of(
                finding("PAYMENT", "NO_ISSUE", List.of()),
                finding("DELIVERY", "NO_ISSUE", List.of()),
                finding("ACCEPTANCE", "NO_ISSUE", List.of()),
                finding("IP", "NO_ISSUE", List.of()),
                finding("LIABILITY", "NO_ISSUE", List.of())));
        review.put("revisions", List.of(Map.of("rule_id", "PAYMENT", "block_id", "p0001")));
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "submit_review", review))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("NO_ISSUE 检查项不得产生修改候选");
    }

    @Test
    void 证据块未读覆盖被拒() {
        // 只读 p0001，p0003 未覆盖
        toolGatewayService.execute(runId, "read_contract_blocks", Map.of("block_ids", List.of("p0001")));
        Map<String, Object> review = review(List.of(
                finding("PAYMENT", "RISK", List.of(evidence("p0003", "付款条件"))),
                finding("DELIVERY", "RISK", List.of(evidence("p0001", "技术服务合同"))),
                finding("ACCEPTANCE", "RISK", List.of(evidence("p0001", "技术服务合同"))),
                finding("IP", "RISK", List.of(evidence("p0001", "技术服务合同"))),
                finding("LIABILITY", "RISK", List.of(evidence("p0001", "技术服务合同")))));
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "submit_review", review))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("证据块未读取覆盖");
    }

    private void readAll() {
        toolGatewayService.execute(runId, "read_contract_blocks",
                Map.of("block_ids", List.of("p0001", "p0003")));
    }

    private static Map<String, Object> review(List<Map<String, Object>> findings) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("findings", findings);
        return m;
    }

    private static Map<String, Object> finding(String ruleId, String status, List<Map<String, Object>> evidence) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("rule_id", ruleId);
        f.put("status", status);
        f.put("explanation", "说明");
        f.put("evidence", evidence);
        return f;
    }

    private static Map<String, Object> evidence(String blockId, String quote) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("block_id", blockId);
        e.put("quote", quote);
        return e;
    }
}
