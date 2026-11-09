package com.contractreview.service;

import com.contractreview.agent.RunDispatcher;
import com.contractreview.common.ConflictException;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 外部调用人工核对闭环测试（M3-4，AC-RUN-006）。
 *
 * <p>发送结果不明（UNCERTAIN）→ 运行 PENDING；人工核对三结论：CONFIRMED_DONE 推进继续、
 * CONFIRMED_NOT_SENT 转 FAILED、INCONCLUSIVE 保持 PENDING。禁止自动重发、不切换供应商。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class ManualReviewTest {

    private static final String SHA = "c".repeat(64);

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

    @Autowired ManualReviewService manualReviewService;
    @Autowired JdbcClient db;

    @MockitoBean RunDispatcher runDispatcher;

    private String runId;
    private long callId;

    @BeforeEach
    void seed() {
        runId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, knowledge_base_version_id, model_identifier,
                     query_date, request_sha256)
                VALUES (:id, 'QUESTION', 'PENDING', 'OFFLINE', 'cccccccc-0000-4000-8000-000000000001',
                        'offline-dummy', :date, :sha)
                """)
                .param("id", runId).param("date", LocalDate.now()).param("sha", "a".repeat(64)).update();
        org.springframework.jdbc.support.GeneratedKeyHolder keyHolder =
                new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.sql("""
                INSERT INTO external_call
                    (run_id, step_no, call_kind, provider, tool_name, request_sha256, request_summary, send_state)
                VALUES (:runId, 9, 'LEGAL_MCP', 'SIMULATED', 'search_legal_references', :sha, '{}', 'UNCERTAIN')
                """)
                .param("runId", runId).param("sha", SHA)
                .update(keyHolder, "id");
        callId = keyHolder.getKey().longValue();
    }

    @Test
    void 确认已发送完成推进运行继续() {
        manualReviewService.review(runId, callId, "tester", "供应商回执", SHA, "CONFIRMED_DONE");

        assertThat(sendState()).isEqualTo("DONE");
        assertThat(runStatus()).isEqualTo("RUNNING");
        assertThat(reviewCount()).isEqualTo(1);
    }

    @Test
    void 确认未发送转失败() {
        manualReviewService.review(runId, callId, "tester", "供应商确认未收到", SHA, "CONFIRMED_NOT_SENT");

        assertThat(sendState()).isEqualTo("FAILED");
        assertThat(runStatus()).isEqualTo("FAILED");
        assertThat(reviewCount()).isEqualTo(1);
    }

    @Test
    void 不明确保持待处理() {
        manualReviewService.review(runId, callId, "tester", "无法确认", SHA, "INCONCLUSIVE");

        assertThat(sendState()).isEqualTo("UNCERTAIN");
        assertThat(runStatus()).isEqualTo("PENDING");
        assertThat(reviewCount()).isEqualTo(1);
    }

    @Test
    void 非UNCERTAIN调用拒绝核对() {
        db.sql("UPDATE external_call SET send_state = 'DONE', response_sha256 = :sha WHERE id = :id")
                .param("sha", SHA).param("id", callId).update();
        assertThatThrownBy(() -> manualReviewService.review(runId, callId, "tester",
                "依据", SHA, "CONFIRMED_DONE"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("仅 UNCERTAIN");
    }

    @Test
    void 请求指纹不一致拒绝核对() {
        assertThatThrownBy(() -> manualReviewService.review(runId, callId, "tester",
                "依据", "d".repeat(64), "CONFIRMED_DONE"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("请求指纹不一致");
    }

    private String sendState() {
        return db.sql("SELECT send_state FROM external_call WHERE id = :id")
                .param("id", callId).query(String.class).single();
    }

    private String runStatus() {
        return db.sql("SELECT status FROM agent_run WHERE id = :id")
                .param("id", runId).query(String.class).single();
    }

    private Integer reviewCount() {
        return db.sql("SELECT COUNT(*) FROM manual_call_review WHERE call_id = :id")
                .param("id", callId).query(Integer.class).single();
    }
}
