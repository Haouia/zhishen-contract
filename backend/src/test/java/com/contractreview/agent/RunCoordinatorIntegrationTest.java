package com.contractreview.agent;

import com.contractreview.agent.AgentStateMachine.RunStatus;
import com.contractreview.common.ConflictException;
import com.contractreview.common.IdempotencyService;
import com.contractreview.persistence.RunRepository;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 运行协调器集成测试（Testcontainers MySQL）：createRun 同事务落库 + 幂等 +
 * 状态迁移写历史 + 计数上限强制。
 *
 * <p>Flyway 从头执行 V1~V3（覆盖 application.yml 的 baseline 配置）。每个测试方法
 * 在事务内运行，结束即回滚，测试之间不相互污染。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class RunCoordinatorIntegrationTest {

    private static final String BOOTSTRAP_KB = "cccccccc-0000-4000-8000-000000000001";

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.26")
            .withDatabaseName("contract_review")
            // 允许无 SUPER 权限创建触发器（binlog 开启时必需）
            .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl()
                + "?useUnicode=true&characterEncoding=utf8&connectionTimeZone=UTC"
                + "&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&useSSL=false");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        // 全新空库：关闭 baseline，让 Flyway 从头执行 V1~V3
        registry.add("spring.flyway.baseline-on-migrate", () -> "false");
        registry.add("spring.flyway.baseline-version", () -> "0");
    }

    @Autowired RunCoordinator runCoordinator;
    @Autowired RunRepository runRepository;
    @Autowired AgentStateMachine stateMachine;
    @Autowired IdempotencyService idempotencyService;
    @Autowired JdbcClient db;

    @Test
    void createRun同事务落库且幂等() {
        String key = UUID.randomUUID().toString();
        String sha = "a".repeat(64);
        RunCoordinator.CreateRunRequest req = questionRequest(key, sha);

        String runId = runCoordinator.createRun(req);
        assertThat(runId).isNotBlank();

        // 幂等记录在业务落库成功后同事务收口为 COMPLETED
        assertThat(db.sql("""
                SELECT state FROM idempotency_record
                 WHERE scope = 'CREATE_QUESTION' AND idempotency_key = :key
                """).param("key", key).query(String.class).single()).isEqualTo("COMPLETED");

        // 幂等命中：同键同摘要返回同一 runId
        assertThat(runCoordinator.createRun(req)).isEqualTo(runId);

        // 同键异摘要：抛冲突，不覆盖
        RunCoordinator.CreateRunRequest conflicting = questionRequest(key, "b".repeat(64));
        assertThatThrownBy(() -> runCoordinator.createRun(conflicting))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void 状态迁移写历史且终态锁定() {
        String runId = runCoordinator.createRun(questionRequest(UUID.randomUUID().toString(), "c".repeat(64)));

        assertThat(stateMachine.transition(runId, RunStatus.QUEUED, RunStatus.RUNNING, "开始")).isTrue();
        assertThat(stateMachine.transition(runId, RunStatus.RUNNING, RunStatus.COMPLETED, "完成")).isTrue();

        // 终态不可再迁移
        assertThatThrownBy(() -> stateMachine.transition(runId, RunStatus.COMPLETED, RunStatus.FAILED, "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 计数上限用受影响行数强制() {
        String runId = runCoordinator.createRun(questionRequest(UUID.randomUUID().toString(), "d".repeat(64)));

        for (int i = 0; i < 8; i++) {
            assertThat(runRepository.tryIncrementModelRounds(runId)).isTrue();
        }
        // 达到上限后再递增失败（受影响行数 = 0）
        assertThat(runRepository.tryIncrementModelRounds(runId)).isFalse();
    }

    private static RunCoordinator.CreateRunRequest questionRequest(String key, String requestSha256) {
        return new RunCoordinator.CreateRunRequest(
                "QUESTION", "OFFLINE",
                null, BOOTSTRAP_KB, null, null, "offline-dummy", LocalDate.now(), requestSha256,
                null, null, null, null,
                "测试问题", "CURRENT_CONTRACT", null,
                java.util.List.of(), java.util.List.of(), key);
    }
}
