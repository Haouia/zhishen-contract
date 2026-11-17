package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
 * 运行查询集成测试（T2.8，Testcontainers MySQL）：GET /api/runs/{id} + /events + /calls。
 */
@Testcontainers
@SpringBootTest
@Transactional
class RunQueryIntegrationTest {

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

    @Autowired RunQueryService runQueryService;
    @Autowired JdbcClient db;

    private String runId;

    @BeforeEach
    void seed() {
        runId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, knowledge_base_version_id, review_rule_version_id,
                     model_profile_id, model_identifier, query_date, request_sha256)
                VALUES (:id, 'QUESTION', 'RUNNING', 'OFFLINE', :kb, :rule,
                        :model, 'offline-dummy', :queryDate, :sha)
                """)
                .param("id", runId).param("kb", BOOTSTRAP_KB).param("rule", ACTIVE_RULE)
                .param("model", OFFLINE_DUMMY).param("queryDate", LocalDate.now())
                .param("sha", "a".repeat(64)).update();
        db.sql("""
                INSERT INTO run_event (run_id, seq_no, event_type, status, message)
                VALUES (:runId, 1, 'RUN_STATUS', 'OK', '开始运行')
                """).param("runId", runId).update();
        db.sql("""
                INSERT INTO external_call
                    (run_id, step_no, call_kind, provider, request_sha256, send_state, response_sha256)
                VALUES (:runId, 1, 'MODEL', 'offline-script-not-ai', :sha, 'DONE', :respSha)
                """).param("runId", runId).param("sha", "b".repeat(64))
                .param("respSha", "c".repeat(64)).update();
    }

    @Test
    void 查询运行详情() {
        Map<String, Object> run = runQueryService.getRun(runId);
        assertThat(run.get("id")).isEqualTo(runId);
        assertThat(run.get("runType")).isEqualTo("QUESTION");
        assertThat(run.get("status")).isEqualTo("RUNNING");
        assertThat(run.get("mode")).isEqualTo("OFFLINE");
        assertThat(run.get("totalTokens")).isNull();
    }

    @Test
    void 已落库的模型调用汇总用量并跳过失败调用() {
        db.sql("""
                UPDATE external_call SET usage_json = JSON_OBJECT('input_tokens', 120, 'output_tokens', 30)
                 WHERE run_id = :runId AND step_no = 1
                """).param("runId", runId).update();
        db.sql("""
                INSERT INTO external_call
                    (run_id, step_no, call_kind, provider, request_sha256, send_state, response_sha256, usage_json)
                VALUES (:runId, 2, 'MODEL', 'DEEPSEEK', REPEAT('d',64), 'DONE', REPEAT('e',64),
                        JSON_OBJECT('input_tokens', 10, 'output_tokens', 5)),
                       (:runId, 3, 'MODEL', 'DEEPSEEK', REPEAT('f',64), 'FAILED', NULL,
                        JSON_OBJECT('input_tokens', 999, 'output_tokens', 999))
                """).param("runId", runId).update();

        assertThat(runQueryService.getRun(runId))
                .containsEntry("inputTokens", 130L).containsEntry("outputTokens", 35L)
                .containsEntry("totalTokens", 165L);
    }

    @Test
    void 查询运行事件流() {
        List<Map<String, Object>> events = runQueryService.listEvents(runId);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("eventType")).isEqualTo("RUN_STATUS");
        assertThat(events.get(0).get("seqNo")).isEqualTo(1);
    }

    @Test
    void 查询运行外部调用() {
        List<Map<String, Object>> calls = runQueryService.listCalls(runId);
        assertThat(calls).hasSize(1);
        assertThat(calls.get(0).get("stepNo")).isEqualTo(1);
        assertThat(calls.get(0).get("sendState")).isEqualTo("DONE");
    }

    @Test
    void 查询不存在的运行返回404() {
        assertThatThrownBy(() -> runQueryService.getRun(UUID.randomUUID().toString()))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.NOT_FOUND));
    }
}
