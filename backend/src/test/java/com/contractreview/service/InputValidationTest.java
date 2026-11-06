package com.contractreview.service;

import com.contractreview.agent.RunCoordinator;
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

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 输入与幂等校验测试（M1-8）。
 *
 * <p>验证：审查规则版本须存在且 ACTIVE；幂等键非空（拒绝空/空白）；确认接口对同版本
 * 同类型但载荷不同的请求返回 409，不静默复用旧记录。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class InputValidationTest {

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

    @Autowired RunCoordinator runCoordinator;
    @Autowired ApprovalService approvalService;
    @Autowired ReviewService reviewService;
    @Autowired JdbcClient db;

    @MockitoBean PythonClient pythonClient;

    private String versionId;

    @BeforeEach
    void seed() {
        String contractId = UUID.randomUUID().toString();
        versionId = UUID.randomUUID().toString();
        db.sql("INSERT INTO contract (id, title, contract_type, status) VALUES (:id, 'c.docx', '技术服务合同', 'ACTIVE')")
                .param("id", contractId).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version)
                VALUES (:id, :cid, 1, 'FILE', 'DOCX', :text, :sha, :count, 'docx-parser', 'v1', 'v1')
                """)
                .param("id", versionId).param("cid", contractId).param("text", "技术服务合同。")
                .param("sha", "f".repeat(64)).param("count", 10).update();
    }

    @Test
    void 幂等键空被拒() {
        assertThatThrownBy(() -> runCoordinator.createRun(new RunCoordinator.CreateRunRequest(
                "QUESTION", "OFFLINE", null, BOOTSTRAP_KB, null, OFFLINE_DUMMY, "offline-dummy",
                LocalDate.now(), "a".repeat(64), null, null, null, null,
                "问题", "CURRENT_CONTRACT", null, List.of(), List.of(), "  ")))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
    }

    @Test
    void 确认载荷不同被拒() {
        approvalService.confirm(versionId, "PARTY", "甲公司", "SERVICE_PROVIDER", null, "tester", null);
        // 同版本同类型、不同主体名称 → 409，不静默复用
        assertThatThrownBy(() -> approvalService.confirm(versionId, "PARTY", "乙公司", "SERVICE_PROVIDER", null, "tester", null))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.CONFLICT));
    }

    @Test
    void 非ACTIVE规则版本被拒() {
        Map<String, Object> content = approvalService.confirm(versionId, "CONTENT", null, null, null, "tester", null);
        Map<String, Object> party = approvalService.confirm(versionId, "PARTY", "甲公司", "SERVICE_PROVIDER", null, "tester", null);

        String retiredRule = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO review_rule_version (id, version_label, scope, content_sha256, status)
                VALUES (:id, 'retired-v1', 'scope', :sha, 'RETIRED')
                """).param("id", retiredRule).param("sha", "b".repeat(64)).update();

        assertThatThrownBy(() -> reviewService.createReviewRun(new ReviewService.CreateReviewRequest(
                versionId, (String) content.get("id"), (String) party.get("id"),
                BOOTSTRAP_KB, retiredRule, OFFLINE_DUMMY, "key")))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.CONFLICT));
    }
}
