package com.contractreview.service;

import com.contractreview.common.ConflictException;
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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 无修改候选完成审查测试（M1-3）。
 *
 * <p>审查可能零候选（如五项全 NO_ISSUE）：空候选 + 空接受集合应生成
 * {@code no_content_change=1} 的决定并完成运行（AWAITING_APPROVAL→COMPLETED），
 * 不生成子版本；空候选 + 非空 acceptedIds 仍拒绝（VALIDATION_ERROR）。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class NoCandidateApprovalTest {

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
                VALUES (:id, :contractId, 1, 'FILE', 'DOCX', '付款条件：30 日内支付全部款项。', :sha, 20,
                        'docx-parser', 'v1', 'v1')
                """)
                .param("id", versionId).param("contractId", contractId)
                .param("sha", "f".repeat(64)).update();

        runId = UUID.randomUUID().toString();
        // 审查运行已进入 AWAITING_APPROVAL，但未落任何 review_revision（零候选）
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
    }

    @Test
    void 无候选空接受生成无内容变更决定并完成() {
        ApprovalService.DecisionResult result = approvalService.applyDecision(runId, List.of(), "tester");

        assertThat(result.noContentChange()).isTrue();
        assertThat(result.acceptedCount()).isZero();
        assertThat(result.rejectedCount()).isZero();
        assertThat(result.resultVersionId()).isNull();

        // 运行完成，且未生成子版本（可导出原确认版本）
        assertThat(statusOf(runId)).isEqualTo("COMPLETED");
        // 状态迁移由状态机统一写入历史（B3：不再绕过状态机手写 updateStatus/history）
        String reason = db.sql("""
                SELECT reason FROM run_status_history
                 WHERE run_id = :id AND from_status = 'AWAITING_APPROVAL' AND to_status = 'COMPLETED'
                """).param("id", runId).query(String.class).single();
        assertThat(reason).contains("全部拒绝，无内容变更");
        Integer childCount = db.sql("""
                SELECT COUNT(*) FROM contract_version WHERE parent_version_id = :versionId
                """).param("versionId", versionId).query(Integer.class).single();
        assertThat(childCount).isZero();
    }

    @Test
    void 无候选非空接受仍被拒绝() {
        assertThatThrownBy(() -> approvalService.applyDecision(runId, List.of("cand-x"), "tester"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("未知候选");
        // 运行未完成
        assertThat(statusOf(runId)).isEqualTo("AWAITING_APPROVAL");
    }

    private String statusOf(String runId) {
        return db.sql("SELECT status FROM agent_run WHERE id = :id")
                .param("id", runId).query(String.class).single();
    }
}
