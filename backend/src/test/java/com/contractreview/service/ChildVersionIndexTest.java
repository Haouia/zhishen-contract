package com.contractreview.service;

import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.KbBuildResult;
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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 子版本合同索引测试（M2-3）。
 *
 * <p>修改决定生成子版本后必须重建该版本合同索引，否则历史问答检索不到；索引为派生
 * 产物，构建失败不阻断业务（决定/子版本已落库），但该版本须标记 {@code FAILED}
 * 且不再参与历史检索（检索端明确降级）。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class ChildVersionIndexTest {

    private static final String ACTIVE_RULE = "bbbbbbbb-0000-4000-8000-000000000001";
    private static final String BOOTSTRAP_KB = "cccccccc-0000-4000-8000-000000000001";
    private static final String OFFLINE_DUMMY = "aaaaaaaa-0000-4000-8000-000000000001";

    private static final String ORIGINAL_TEXT = "付款条件：30 日内支付全部款项。";
    private static final String REPLACEMENT_TEXT = "付款条件：45 日内支付全部款项。";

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

        db.sql("""
                INSERT INTO review_revision
                    (id, candidate_id, review_result_id, rule_id, operation,
                     target_contract_version_id, anchor_block_id, original_text,
                     replacement_text, reason, source_text_sha256)
                VALUES (:id, 'cand-1', :resultId, 'PAYMENT', 'REPLACE', :versionId, 'p0001',
                        :original, :replacement, '付款期限需明确', :sha)
                """).param("id", UUID.randomUUID().toString()).param("resultId", resultId)
                .param("versionId", versionId).param("original", ORIGINAL_TEXT)
                .param("replacement", REPLACEMENT_TEXT).param("sha", "f".repeat(64)).update();
    }

    @Test
    void 接受候选生成子版本并重建索引为BUILT() {
        when(pythonClient.contractBuild(anyString(), anyList()))
                .thenReturn(new KbBuildResult("contract-collection", 1, false,
                        "BAAI/bge-small-zh-v1.5", "bge-small-zh-v1.5"));

        ApprovalService.DecisionResult result = approvalService.applyDecision(runId, List.of("cand-1"), "tester");

        assertThat(result.resultVersionId()).isNotBlank();
        String childId = result.resultVersionId();
        assertThat(runStatus()).isEqualTo("COMPLETED");
        // 子版本派生自被修改版本
        assertThat(parentOf(childId)).isEqualTo(versionId);
        // 索引状态标记 BUILT，可参与历史检索
        assertThat(indexStatusOf(childId)).isEqualTo("BUILT");
        // 索引构建确实以子版本 id 调用（幂等：docId = versionId:blockId）
        verify(pythonClient).contractBuild(eq(childId), anyList());
    }

    @Test
    void 索引构建失败标记FAILED且业务仍完成() {
        when(pythonClient.contractBuild(anyString(), anyList()))
                .thenThrow(new RuntimeException("Python 服务不可达"));

        ApprovalService.DecisionResult result = approvalService.applyDecision(runId, List.of("cand-1"), "tester");

        // 业务事实不受索引失败影响：决定与子版本仍落库、运行完成
        assertThat(result.resultVersionId()).isNotBlank();
        assertThat(runStatus()).isEqualTo("COMPLETED");
        // 索引失败显式标记 FAILED，检索端将跳过该版本并降级
        assertThat(indexStatusOf(result.resultVersionId())).isEqualTo("FAILED");
    }

    private String runStatus() {
        return db.sql("SELECT status FROM agent_run WHERE id = :id")
                .param("id", runId).query(String.class).single();
    }

    private String parentOf(String versionId) {
        return db.sql("SELECT parent_version_id FROM contract_version WHERE id = :id")
                .param("id", versionId).query(String.class).single();
    }

    private String indexStatusOf(String versionId) {
        return db.sql("SELECT index_status FROM contract_version WHERE id = :id")
                .param("id", versionId).query(String.class).single();
    }
}
