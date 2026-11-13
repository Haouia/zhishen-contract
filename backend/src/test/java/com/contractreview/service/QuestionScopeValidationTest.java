package com.contractreview.service;

import com.contractreview.agent.RunDispatcher;
import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.service.QuestionService.CreateQuestionRequest;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 问答范围校验测试（M3-2）。
 *
 * <p>CURRENT_CONTRACT 须至少一个当前版本；CURRENT_AND_HISTORY 须同时含两种；
 * 显式选择类型须与版本实际状态一致；relatedRunId 须存在且为 QUESTION 类型，
 * 补充信息任务沿用原任务查询日期（不改写原任务）。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class QuestionScopeValidationTest {

    private static final String CONTRACT_ID = "22222222-0000-4000-8000-000000000001";
    private static final String CURRENT_ID = "22222222-0000-4000-8000-000000000002";
    private static final String HISTORY_ID = "22222222-0000-4000-8000-000000000003";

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

    @Autowired QuestionService questionService;
    @Autowired JdbcClient db;

    @MockitoBean RunDispatcher runDispatcher;

    @BeforeEach
    void seed() {
        db.sql("INSERT INTO contract (id, title, contract_type, status) "
                + "VALUES (:id, 'dev-01.docx', '技术服务合同', 'ACTIVE')")
                .param("id", CONTRACT_ID).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version)
                VALUES (:id, :cid, 1, 'FILE', 'DOCX', '正文', :sha, 2, 'p', 'v1', 'v1')
                """)
                .param("id", CURRENT_ID).param("cid", CONTRACT_ID).param("sha", "f".repeat(64)).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, parent_version_id, source_kind, source_format,
                     extracted_text, text_sha256, text_char_count, parser_name, parser_version,
                     normalization_version)
                VALUES (:id, :cid, 2, :parent, 'FILE', 'DOCX', '正文', :sha, 2, 'p', 'v1', 'v1')
                """)
                .param("id", HISTORY_ID).param("cid", CONTRACT_ID).param("parent", CURRENT_ID)
                .param("sha", "f".repeat(64)).update();
        db.sql("UPDATE contract SET current_version_id = :vid WHERE id = :cid")
                .param("vid", CURRENT_ID).param("cid", CONTRACT_ID).update();
    }

    private CreateQuestionRequest req(String scope, List<String> versionIds, List<String> kinds,
            String relatedRunId, String idemKey) {
        return new CreateQuestionRequest("付款条件如何？", scope, versionIds, kinds, relatedRunId,
                null, null, idemKey);
    }

    @Test
    void 空范围被拒() {
        assertThatThrownBy(() -> questionService.createQuestionRun(
                req("CURRENT_CONTRACT", List.of(), null, null, "k-1")))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("至少需要一个合同版本");
    }

    @Test
    void 当前合同范围含历史版本被拒() {
        assertThatThrownBy(() -> questionService.createQuestionRun(
                req("CURRENT_CONTRACT", List.of(HISTORY_ID), null, null, "k-2")))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.VALIDATION_ERROR))
                .hasMessageContaining("至少一个当前合同版本");
    }

    @Test
    void 历史范围接受历史版本() {
        String runId = questionService.createQuestionRun(
                req("HISTORY_CONTRACTS", List.of(HISTORY_ID), null, null, "k-3"));
        assertThat(runId).isNotBlank();
    }

    @Test
    void 选择未启用模型档案被拒() {
        assertThatThrownBy(() -> questionService.createQuestionRun(
                new CreateQuestionRequest("付款条件如何？", "HISTORY_CONTRACTS", List.of(HISTORY_ID),
                        null, null, null, "aaaaaaaa-0000-4000-8000-000000000003", "k-live-1")))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.MODEL_DISABLED));
    }

    @Test
    void 选择启用模型档案创建LIVE运行() {
        db.sql("UPDATE model_profile SET is_enabled = 1 WHERE id = 'aaaaaaaa-0000-4000-8000-000000000003'")
                .update();
        String runId = questionService.createQuestionRun(
                new CreateQuestionRequest("付款条件如何？", "HISTORY_CONTRACTS", List.of(HISTORY_ID),
                        null, null, null, "aaaaaaaa-0000-4000-8000-000000000003", "k-live-2"));
        assertThat(runId).isNotBlank();
        assertThat(db.sql("SELECT mode FROM agent_run WHERE id = :id").param("id", runId)
                .query(String.class).single()).isEqualTo("LIVE");
    }

    @Test
    void 当前与历史范围仅当前被拒() {
        assertThatThrownBy(() -> questionService.createQuestionRun(
                req("CURRENT_AND_HISTORY", List.of(CURRENT_ID), null, null, "k-4")))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("必须同时包含当前与历史版本");
    }

    @Test
    void 当前与历史范围同时包含接受() {
        String runId = questionService.createQuestionRun(
                req("CURRENT_AND_HISTORY", List.of(CURRENT_ID, HISTORY_ID), null, null, "k-5"));
        assertThat(runId).isNotBlank();
    }

    @Test
    void 显式选择类型与实际状态不一致被拒() {
        // HISTORY_ID 实际为历史版本，显式标注 CURRENT → 种类不一致
        assertThatThrownBy(() -> questionService.createQuestionRun(
                req("HISTORY_CONTRACTS", List.of(HISTORY_ID), List.of("CURRENT"), null, "k-6")))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("选择类型与版本实际状态不一致");
    }

    @Test
    void 关联任务不存在被拒() {
        assertThatThrownBy(() -> questionService.createQuestionRun(
                req("CURRENT_CONTRACT", List.of(CURRENT_ID), null, "no-such-run", "k-7")))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.NOT_FOUND))
                .hasMessageContaining("关联原任务不存在");
    }

    @Test
    void 关联任务非问答被拒() {
        String reviewRun = UUID.randomUUID().toString();
        seedRun(reviewRun, "REVIEW", LocalDate.of(2024, 1, 15));
        assertThatThrownBy(() -> questionService.createQuestionRun(
                req("CURRENT_CONTRACT", List.of(CURRENT_ID), null, reviewRun, "k-8")))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("关联任务必须是问答任务");
    }

    @Test
    void 补充信息任务沿用原查询日期() {
        String originalRun = UUID.randomUUID().toString();
        LocalDate originalDate = LocalDate.of(2024, 1, 15);
        seedRun(originalRun, "QUESTION", originalDate);

        String runId = questionService.createQuestionRun(
                req("CURRENT_CONTRACT", List.of(CURRENT_ID), null, originalRun, "k-9"));
        assertThat(runId).isNotBlank();
        LocalDate newDate = db.sql("SELECT query_date FROM agent_run WHERE id = :id")
                .param("id", runId).query(LocalDate.class).single();
        assertThat(newDate).isEqualTo(originalDate);
    }

    private void seedRun(String runId, String runType, LocalDate queryDate) {
        if ("REVIEW".equals(runType)) {
            // REVIEW 运行须满足 chk_ar_type_guard（绑定合同版本 + 规则版本）
            db.sql("""
                    INSERT INTO agent_run
                        (id, run_type, status, mode, contract_version_id, knowledge_base_version_id,
                         review_rule_version_id, model_profile_id, model_identifier, query_date, request_sha256)
                    VALUES (:id, 'REVIEW', 'COMPLETED', 'OFFLINE', :cv,
                            'cccccccc-0000-4000-8000-000000000001',
                            'bbbbbbbb-0000-4000-8000-000000000001',
                            'aaaaaaaa-0000-4000-8000-000000000001', 'offline-dummy', :date, :sha)
                    """)
                    .param("id", runId).param("cv", CURRENT_ID).param("date", queryDate)
                    .param("sha", "a".repeat(64)).update();
            return;
        }
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, knowledge_base_version_id, model_profile_id,
                     model_identifier, query_date, request_sha256)
                VALUES (:id, 'QUESTION', 'COMPLETED', 'OFFLINE', 'cccccccc-0000-4000-8000-000000000001',
                        'aaaaaaaa-0000-4000-8000-000000000001', 'offline-dummy', :date, :sha)
                """)
                .param("id", runId).param("date", queryDate).param("sha", "a".repeat(64)).update();
        // fk_qt_related 指向 question_task(run_id)：关联原任务必须有 question_task 行
        db.sql("INSERT INTO question_task (run_id, question_text, scope_mode) "
                + "VALUES (:id, '原问题', 'CURRENT_CONTRACT')").param("id", runId).update();
    }
}
