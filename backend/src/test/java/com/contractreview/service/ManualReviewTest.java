package com.contractreview.service;

import com.contractreview.agent.RunDispatcher;
import com.contractreview.common.ConflictException;
import com.contractreview.budget.BudgetService;
import com.contractreview.common.ErrorCode;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 外部调用人工核对闭环测试（M3-4，AC-RUN-006）。
 *
 * <p>发送结果不明（UNCERTAIN）→ 运行 PENDING；CONFIRMED_DONE 须补齐响应后继续、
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
        registry.add("app.deepseek.input-price-yuan-per-million", () -> "1");
        registry.add("app.deepseek.output-price-yuan-per-million", () -> "2");
    }

    @Autowired ManualReviewService manualReviewService;
    @Autowired JdbcClient db;
    @Autowired BudgetService budgetService;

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
                VALUES (:id, 'QUESTION', 'PENDING', 'LIVE', 'cccccccc-0000-4000-8000-000000000001',
                        'deepseek-chat', :date, :sha)
                """)
                .param("id", runId).param("date", LocalDate.now()).param("sha", "a".repeat(64)).update();
        org.springframework.jdbc.support.GeneratedKeyHolder keyHolder =
                new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.sql("""
                INSERT INTO external_call
                    (run_id, step_no, call_kind, provider, tool_name, request_sha256, request_summary, send_state)
                VALUES (:runId, 1, 'MODEL', 'SIMULATED', NULL, :sha, '{}', 'UNCERTAIN')
                """)
                .param("runId", runId).param("sha", SHA)
                .update(keyHolder, "id");
        callId = keyHolder.getKey().longValue();
    }

    @Test
    void 确认已发送但缺少实际响应时仍待核对() {
        budgetService.reserve(runId, callId, 2048L);
        Map<String, Object> result = manualReviewService.review(runId, callId, "tester", "供应商回执", SHA,
                "CONFIRMED_DONE", null);

        assertThat(sendState()).isEqualTo("UNCERTAIN");
        assertThat(runStatus()).isEqualTo("PENDING");
        assertThat(reviewCount()).isEqualTo(1);
        assertThat(result.get("responseRequired")).isEqualTo(true);
        assertThat(db.sql("SELECT reserved_micro FROM budget_account WHERE id=1").query(Long.class).single())
                .isEqualTo(2048L);
        verify(runDispatcher, never()).rerun(runId);
    }

    @Test
    void 有效模型响应可复用并按用量结算后恢复() {
        budgetService.reserve(runId, callId, 2048L);
        manualReviewService.review(runId, callId, "tester", "供应商原始响应", SHA, "CONFIRMED_DONE",
                modelResponse("{}", 100));

        assertThat(sendState()).isEqualTo("DONE");
        assertThat(runStatus()).isEqualTo("RUNNING");
        assertThat(db.sql("SELECT response_payload FROM external_call WHERE id=:id")
                .param("id", callId).query(String.class).single()).contains("submit_answer").doesNotContain("manuallyConfirmedDone");
        assertThat(db.sql("SELECT cost_estimate_micro FROM external_call WHERE id=:id")
                .param("id", callId).query(Long.class).single()).isEqualTo(200L);
        assertThat(db.sql("SELECT reserved_micro FROM budget_account WHERE id=1").query(Long.class).single()).isZero();
        assertThat(db.sql("SELECT COUNT(*) FROM budget_ledger WHERE call_id=:id")
                .param("id", callId).query(Integer.class).single()).isEqualTo(3);
        assertThatThrownBy(() -> manualReviewService.review(runId, callId, "tester", "重复核对", SHA,
                "CONFIRMED_DONE", modelResponse("{}", 100))).isInstanceOf(ConflictException.class);
        assertThat(reviewCount()).isEqualTo(1);
        verify(runDispatcher).rerun(runId);
    }

    @Test
    void 无效响应不改变状态预算或审计() {
        budgetService.reserve(runId, callId, 2048L);
        for (Map<String, Object> response : List.of(Map.<String, Object>of(), modelResponse("}", 100),
                modelResponse("", 100), modelResponse("[]", 100), modelResponse("{}", -1))) {
            assertThatThrownBy(() -> manualReviewService.review(runId, callId, "tester", "错误回填", SHA,
                    "CONFIRMED_DONE", response))
                    .isInstanceOf(ConflictException.class)
                    .satisfies(e -> assertThat(((ConflictException) e).errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR));
        }
        assertThat(sendState()).isEqualTo("UNCERTAIN");
        assertThat(runStatus()).isEqualTo("PENDING");
        assertThat(reviewCount()).isZero();
        assertThat(db.sql("SELECT reserved_micro FROM budget_account WHERE id=1").query(Long.class).single())
                .isEqualTo(2048L);
        verify(runDispatcher, never()).rerun(runId);
    }

    @Test
    void 补查缺少响应不得伪造结果或自动重发() {
        db.sql("UPDATE external_call SET call_kind='LEGAL_MCP' WHERE id=:id").param("id", callId).update();
        manualReviewService.review(runId, callId, "tester", "仅确认发送", SHA, "CONFIRMED_DONE", null);
        assertThat(sendState()).isEqualTo("UNCERTAIN");
        assertThat(runStatus()).isEqualTo("PENDING");
        verify(runDispatcher, never()).rerun(runId);
    }

    private Map<String, Object> modelResponse(String arguments, int promptTokens) {
        return Map.of("choices", List.of(Map.of("message", Map.of("role", "assistant", "tool_calls", List.of(
                        Map.of("id", "call-1", "type", "function", "function",
                                Map.of("name", "submit_answer", "arguments", arguments)))))),
                "usage", Map.of("prompt_tokens", promptTokens, "completion_tokens", 50));
    }

    @Test
    void 确认未发送转失败() {
        manualReviewService.review(runId, callId, "tester", "供应商确认未收到", SHA, "CONFIRMED_NOT_SENT", null);

        assertThat(sendState()).isEqualTo("FAILED");
        assertThat(runStatus()).isEqualTo("FAILED");
        assertThat(reviewCount()).isEqualTo(1);
    }

    @Test
    void 不明确保持待处理() {
        manualReviewService.review(runId, callId, "tester", "无法确认", SHA, "INCONCLUSIVE", null);

        assertThat(sendState()).isEqualTo("UNCERTAIN");
        assertThat(runStatus()).isEqualTo("PENDING");
        assertThat(reviewCount()).isEqualTo(1);
    }

    @Test
    void 非UNCERTAIN调用拒绝核对() {
        db.sql("UPDATE external_call SET send_state = 'DONE', response_sha256 = :sha WHERE id = :id")
                .param("sha", SHA).param("id", callId).update();
        assertThatThrownBy(() -> manualReviewService.review(runId, callId, "tester",
                "依据", SHA, "CONFIRMED_DONE", null))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("仅 UNCERTAIN");
    }

    @Test
    void 请求指纹不一致拒绝核对() {
        assertThatThrownBy(() -> manualReviewService.review(runId, callId, "tester",
                "依据", "d".repeat(64), "CONFIRMED_DONE", null))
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
