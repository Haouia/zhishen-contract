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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 原文读取与引用范围测试（M1-4）。
 *
 * <p>验证 read_reference 与 submit_answer 引用不越权：审查只读本 run 合同版本、问答只读
 * question_task_contract 选定版本、知识引用/补读只读当前 run 知识库版本成员（PUBLISHED）。
 * 越权统一 VALIDATION_ERROR，不泄露其他版本内容。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class ReferenceScopeTest {

    private static final String VERSION_A = "11111111-0000-4000-8000-000000000001";
    private static final String VERSION_B = "11111111-0000-4000-8000-000000000002";
    private static final String CONTRACT_A = "11111111-0000-4000-8000-000000000003";
    private static final String CONTRACT_B = "11111111-0000-4000-8000-000000000004";
    private static final String KB = "dddddddd-0000-4000-8000-000000000001";
    private static final String SOURCE = "dddddddd-0000-4000-8000-000000000002";
    private static final String SNAPSHOT_MEMBER = "dddddddd-0000-4000-8000-000000000003";
    private static final String SNAPSHOT_OTHER = "dddddddd-0000-4000-8000-000000000004";
    private static final String OFFLINE_DUMMY = "aaaaaaaa-0000-4000-8000-000000000001";
    private static final String ACTIVE_RULE = "bbbbbbbb-0000-4000-8000-000000000001";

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

    @BeforeEach
    void seed() {
        seedContract(CONTRACT_A, VERSION_A, "甲条款内容。");
        seedContract(CONTRACT_B, VERSION_B, "乙条款内容。");
        seedKnowledge();
        when(pythonClient.validateAnswer(any())).thenAnswer(inv -> mapper.valueToTree(inv.getArgument(0)));
    }

    private void seedContract(String contractId, String versionId, String blockText) {
        db.sql("INSERT INTO contract (id, title, contract_type, status) VALUES (:id, 'c.docx', '技术服务合同', 'ACTIVE')")
                .param("id", contractId).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version)
                VALUES (:id, :cid, 1, 'FILE', 'DOCX', :text, :sha, :count, 'docx-parser', 'v1', 'v1')
                """)
                .param("id", versionId).param("cid", contractId).param("text", blockText)
                .param("sha", "f".repeat(64)).param("count", blockText.length()).update();
        db.sql("""
                INSERT INTO contract_block
                    (id, contract_version_id, block_id, seq_no, block_type, text, char_count,
                     locator_type, docx_paragraph_no, locator_json)
                VALUES (:id, :vid, 'p0001', 1, 'PARAGRAPH', :text, :count, 'DOCX_BODY', 1, JSON_OBJECT())
                """)
                .param("id", UUID.randomUUID().toString()).param("vid", versionId)
                .param("text", blockText).param("count", blockText.length()).update();
    }

    private void seedKnowledge() {
        db.sql("""
                INSERT INTO knowledge_source (id, source_code, title, source_type, issuing_authority, jurisdiction, source_origin)
                VALUES (:id, 'src-1', '法规R', 'LAW', '机关', '中国大陆', 'MANUAL_IMPORT')
                """).param("id", SOURCE).update();
        db.sql("""
                INSERT INTO knowledge_base_version
                    (id, version_label, status, embedding_model, embedding_model_version, chunk_config, retrieval_config)
                VALUES (:id, 'kb-test', 'VALIDATED', 'bge-small-zh-v1.5', 'v1', JSON_OBJECT(), JSON_OBJECT())
                """).param("id", KB).update();
        db.sql("""
                INSERT INTO knowledge_snapshot
                    (id, source_id, revision_no, version_label, title, content, content_sha256,
                     fetched_at, obtained_via, publish_status, published_at, published_kb_version_id, verified_at)
                VALUES (:id, :sid, 1, 'v1', '法规R', '第一条 内容。', :sha, NOW(3), 'MANUAL_IMPORT',
                     'PUBLISHED', NOW(3), :publishedKb, NOW(3))
                """).param("id", SNAPSHOT_MEMBER).param("sid", SOURCE).param("sha", "b".repeat(64))
                .param("publishedKb", KB).update();
        db.sql("""
                INSERT INTO knowledge_snapshot
                    (id, source_id, revision_no, version_label, title, content, content_sha256,
                     fetched_at, obtained_via, publish_status, published_at, published_kb_version_id, verified_at)
                VALUES (:id, :sid, 2, 'v2', '法规R', '第二条 内容。', :sha, NOW(3), 'MANUAL_IMPORT',
                     'PUBLISHED', NOW(3), :publishedKb, NOW(3))
                """).param("id", SNAPSHOT_OTHER).param("sid", SOURCE).param("sha", "c".repeat(64))
                .param("publishedKb", KB).update();
        db.sql("""
                INSERT INTO knowledge_chunk
                    (snapshot_id, chunk_id, seq_no, chunk_type, text, char_start, char_end, content_sha256)
                VALUES (:sid, 'c0001', 1, 'ARTICLE', '第一条 内容。', 0, 7, :sha)
                """).param("sid", SNAPSHOT_MEMBER).param("sha", "b".repeat(64)).update();
        db.sql("""
                INSERT INTO knowledge_chunk
                    (snapshot_id, chunk_id, seq_no, chunk_type, text, char_start, char_end, content_sha256)
                VALUES (:sid, 'c0002', 1, 'ARTICLE', '第二条 内容。', 0, 7, :sha)
                """).param("sid", SNAPSHOT_OTHER).param("sha", "c".repeat(64)).update();
        // 仅 SNAPSHOT_MEMBER 纳入 KB 版本；SNAPSHOT_OTHER 未纳入（越权校验目标）
        db.sql("""
                INSERT INTO knowledge_base_version_item (kb_version_id, snapshot_id, snapshot_content_sha256)
                VALUES (:kb, :sid, :sha)
                """).param("kb", KB).param("sid", SNAPSHOT_MEMBER).param("sha", "b".repeat(64)).update();
    }

    private String seedReviewRun() {
        String runId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, contract_version_id, knowledge_base_version_id,
                     review_rule_version_id, model_profile_id, model_identifier, query_date, request_sha256)
                VALUES (:id, 'REVIEW', 'RUNNING', 'OFFLINE', :vid, :kb, :rule, :model, 'offline-dummy', :date, :sha)
                """)
                .param("id", runId).param("vid", VERSION_A).param("kb", KB).param("rule", ACTIVE_RULE)
                .param("model", OFFLINE_DUMMY).param("date", LocalDate.now()).param("sha", "a".repeat(64)).update();
        return runId;
    }

    private String seedQuestionRun() {
        String runId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, knowledge_base_version_id, model_profile_id,
                     model_identifier, query_date, request_sha256)
                VALUES (:id, 'QUESTION', 'RUNNING', 'OFFLINE', :kb, :model, 'offline-dummy', :date, :sha)
                """)
                .param("id", runId).param("kb", KB).param("model", OFFLINE_DUMMY)
                .param("date", LocalDate.now()).param("sha", "a".repeat(64)).update();
        db.sql("INSERT INTO question_task (run_id, question_text, scope_mode) VALUES (:id, '问题', 'HISTORY_CONTRACTS')")
                .param("id", runId).update();
        db.sql("""
                INSERT INTO question_task_contract (run_id, contract_version_id, selection_kind, selection_order)
                VALUES (:id, :vid, 'HISTORY', 1)
                """).param("id", runId).param("vid", VERSION_A).update();
        return runId;
    }

    @Test
    void 审查任务读取其他合同版本被拒() {
        String runId = seedReviewRun();
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "read_reference",
                Map.of("reference_id", VERSION_B + ":p0001", "scope", "contract")))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
        // 本 run 版本可读（不越权则放行）
        assertThat(toolGatewayService.execute(runId, "read_reference",
                Map.of("reference_id", VERSION_A + ":p0001", "scope", "contract"))).containsKey("text");
    }

    @Test
    void 问答任务读取未选合同被拒() {
        String runId = seedQuestionRun();
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "read_reference",
                Map.of("reference_id", VERSION_B + ":p0001", "scope", "contract")))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
    }

    @Test
    void 知识补读非版本成员快照被拒() {
        String runId = seedReviewRun();
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "read_reference",
                Map.of("reference_id", SNAPSHOT_OTHER + ":c0002", "scope", "kb")))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
        // 成员快照可读
        assertThat(toolGatewayService.execute(runId, "read_reference",
                Map.of("reference_id", SNAPSHOT_MEMBER + ":c0001", "scope", "kb"))).containsKey("text");
    }

    @Test
    void 问答引用非版本成员chunk被拒() {
        String runId = seedQuestionRun();
        Map<String, Object> answer = Map.of(
                "business_status", "ANSWERED",
                "answer_text", "根据资料回答",
                "citations", List.of(Map.of("doc_id", SNAPSHOT_OTHER + ":c0002", "quote", "第二条 内容。")));
        assertThatThrownBy(() -> toolGatewayService.execute(runId, "submit_answer", answer))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
    }
}
