package com.contractreview.service;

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
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 失效候选持久化测试（M1-5）。
 *
 * <p>修改决定事务在发现候选失效后必须抛冲突回滚，因此失效状态不能写在同一事务里——
 * 须用 {@code REQUIRES_NEW} 独立事务落 {@code INVALIDATED}。本类**不加
 * {@code @Transactional}**：让数据真实提交，才能断言失效状态在回滚后仍然存在。</p>
 *
 * <p>验收：生成候选后改变原文 → 候选持久化为 INVALIDATED（含时间与原因）；再次提交
 * 旧候选 → 拒绝，且不生成子版本、不覆盖新正文。</p>
 */
@Testcontainers
@SpringBootTest
class InvalidationPersistenceTest {

    private static final String ACTIVE_RULE = "bbbbbbbb-0000-4000-8000-000000000001";
    private static final String BOOTSTRAP_KB = "cccccccc-0000-4000-8000-000000000001";
    private static final String OFFLINE_DUMMY = "aaaaaaaa-0000-4000-8000-000000000001";

    private static final String ORIGINAL_TEXT = "付款条件：30 日内支付全部款项。";
    private static final String CHANGED_TEXT = "付款条件：60 日内支付全部款项。";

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

    @Autowired ApprovalService approvalService;
    @Autowired JdbcClient db;

    @MockitoBean PythonClient pythonClient;

    private String runId;
    private String versionId;
    private String revisionId;

    @BeforeEach
    void seed() {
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
                VALUES (:id, :contractId, 1, 'FILE', 'DOCX', :text, :sha, :count,
                        'docx-parser', 'v1', 'v1')
                """)
                .param("id", versionId).param("contractId", contractId)
                .param("text", ORIGINAL_TEXT).param("sha", "f".repeat(64))
                .param("count", ORIGINAL_TEXT.length()).update();
        db.sql("""
                INSERT INTO contract_block
                    (id, contract_version_id, block_id, seq_no, block_type, text, char_count,
                     locator_type, paste_paragraph_no, locator_json)
                VALUES (:id, :versionId, 'p0001', 1, 'PARAGRAPH', :text, :count,
                        'PASTED_TEXT', 1, '{}')
                """)
                .param("id", UUID.randomUUID().toString()).param("versionId", versionId)
                .param("text", ORIGINAL_TEXT).param("count", ORIGINAL_TEXT.length()).update();

        runId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, contract_version_id, knowledge_base_version_id,
                     review_rule_version_id, model_profile_id, model_identifier, query_date, request_sha256)
                VALUES (:id, 'REVIEW', 'AWAITING_APPROVAL', 'OFFLINE', :versionId, :kb, :rule,
                        :model, 'offline-dummy', :queryDate, :sha)
                """)
                .param("id", runId).param("versionId", versionId).param("kb", BOOTSTRAP_KB)
                .param("rule", ACTIVE_RULE).param("model", OFFLINE_DUMMY)
                .param("queryDate", java.time.LocalDate.now()).param("sha", "a".repeat(64)).update();

        String resultId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO review_result
                    (id, run_id, contract_version_id, review_rule_version_id,
                     full_text_covered, coverage_block_count, total_block_count, report_json)
                VALUES (:id, :runId, :versionId, :rule, 0, 0, 1, '{}')
                """).param("id", resultId).param("runId", runId).param("versionId", versionId)
                .param("rule", ACTIVE_RULE).update();

        revisionId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO review_revision
                    (id, candidate_id, review_result_id, rule_id, operation,
                     target_contract_version_id, anchor_block_id, original_text,
                     replacement_text, reason, source_text_sha256)
                VALUES (:id, 'cand-1', :resultId, 'PAYMENT', 'REPLACE', :versionId, 'p0001',
                        :original, :replacement, '付款期限需明确', :sha)
                """).param("id", revisionId).param("resultId", resultId)
                .param("versionId", versionId).param("original", ORIGINAL_TEXT)
                .param("replacement", CHANGED_TEXT).param("sha", "f".repeat(64)).update();
    }

    @Test
    void 原文变化后候选持久化为失效并拒绝() {
        changeBlockText();

        assertThatThrownBy(() -> approvalService.applyDecision(runId, List.of(), "tester"))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.CONFLICT))
                .hasMessageContaining("已标记 INVALIDATED")
                .hasMessageContaining("cand-1");

        Map<String, Object> row = db.sql("""
                SELECT status, invalidated_at, invalidated_reason
                  FROM review_revision WHERE id = :id
                """).param("id", revisionId).query().singleRow();
        assertThat(row.get("status")).isEqualTo("INVALIDATED");
        assertThat(row.get("invalidated_at")).isNotNull();
        assertThat((String) row.get("invalidated_reason")).contains("已变化");
        // 运行未因冲突被完成
        assertThat(runStatus()).isEqualTo("AWAITING_APPROVAL");
    }

    @Test
    void 再次提交旧候选被拒且不覆盖新正文() {
        changeBlockText();
        assertThatThrownBy(() -> approvalService.applyDecision(runId, List.of("cand-1"), "tester"))
                .isInstanceOf(ConflictException.class);

        // 旧候选已被独立事务标记失效；再次接受必须被拒
        assertThatThrownBy(() -> approvalService.applyDecision(runId, List.of("cand-1"), "tester"))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.CONFLICT))
                .hasMessageContaining("不可接受");

        // 未生成子版本、未覆盖新正文、运行仍待审批
        Integer childCount = db.sql("""
                SELECT COUNT(*) FROM contract_version WHERE parent_version_id = :versionId
                """).param("versionId", versionId).query(Integer.class).single();
        assertThat(childCount).isZero();
        String blockText = db.sql("""
                SELECT text FROM contract_block WHERE contract_version_id = :v AND block_id = 'p0001'
                """).param("v", versionId).query(String.class).single();
        assertThat(blockText).isEqualTo(CHANGED_TEXT);
        assertThat(runStatus()).isEqualTo("AWAITING_APPROVAL");
        assertThat(db.sql("SELECT status FROM review_revision WHERE id = :id")
                .param("id", revisionId).query(String.class).single()).isEqualTo("INVALIDATED");
    }

    /** 模拟原文被修改（同时维护 char_count 检查约束）。 */
    private void changeBlockText() {
        db.sql("""
                UPDATE contract_block
                   SET text = :text, char_count = CHAR_LENGTH(:text)
                 WHERE contract_version_id = :versionId AND block_id = 'p0001'
                """).param("text", CHANGED_TEXT).param("versionId", versionId).update();
    }

    private String runStatus() {
        return db.sql("SELECT status FROM agent_run WHERE id = :id")
                .param("id", runId).query(String.class).single();
    }
}
