package com.contractreview.agent;

import com.contractreview.persistence.RunRepository;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.AgentResult;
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

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 排队任务提升测试（M1-2）。
 *
 * <p>验证「槽只绑定 RUNNING + 运行完成后释放槽并自动提升 QUEUED」：同时创建 3 个任务时
 * 呈现 2 RUNNING + 1 QUEUED；任一 RUNNING 完成后，QUEUED 自动转 RUNNING 并完成。</p>
 *
 * <p>不加类级 {@code @Transactional}：{@code RunDispatcher} 在后台线程执行
 * {@code executeRun}，其状态迁移走独立事务；加类级事务会让后台线程 join 测试事务。</p>
 */
@Testcontainers
@SpringBootTest
class RunQueuePromotionTest {

    private static final String BOOTSTRAP_KB = "cccccccc-0000-4000-8000-000000000001";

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

    @Autowired RunDispatcher dispatcher;
    @Autowired RunRepository runRepository;
    @Autowired JdbcClient db;

    @MockitoBean PythonClient pythonClient;

    @Test
    void 运行完成释放槽后自动提升排队任务() throws Exception {
        // agentStart 阻塞在闸门上，模拟两个 RUNNING 任务占住执行槽，直到显式放行
        CountDownLatch gate = new CountDownLatch(1);
        when(pythonClient.agentStart(anyString())).thenAnswer(inv -> {
            gate.await(30, TimeUnit.SECONDS);
            return new AgentResult("COMPLETED", null, null);
        });

        String r1 = insertQueuedRun();
        String r2 = insertQueuedRun();
        String r3 = insertQueuedRun();

        // 前两个取到槽并同步转为 RUNNING；第三个槽满，保持 QUEUED（槽获取与迁移同步完成）
        assertThat(dispatcher.dispatch(r1)).isTrue();
        assertThat(dispatcher.dispatch(r2)).isTrue();
        assertThat(dispatcher.dispatch(r3)).isFalse();
        assertThat(statusOf(r1)).isEqualTo("RUNNING");
        assertThat(statusOf(r2)).isEqualTo("RUNNING");
        assertThat(statusOf(r3)).isEqualTo("QUEUED");

        // 放行：r1/r2 完成并各自释放槽，释放后应自动提升排队中的 r3（无需第三次显式 dispatch）
        gate.countDown();
        awaitStatus(r3, "COMPLETED", 15_000);

        // r3 经 QUEUED→RUNNING→COMPLETED 自动推进，证明被提升且未被重复调度
        assertThat(transitionsOf(r3)).containsExactly("QUEUED->RUNNING", "RUNNING->COMPLETED");
        verify(pythonClient, times(1)).agentStart(r3);
    }

    private String insertQueuedRun() {
        String id = UUID.randomUUID().toString();
        runRepository.insertRun(id, "QUESTION", "OFFLINE", null, BOOTSTRAP_KB, null, null,
                "offline-dummy", LocalDate.now(), "f".repeat(64));
        return id;
    }

    private String statusOf(String runId) {
        return db.sql("SELECT status FROM agent_run WHERE id = :id")
                .param("id", runId).query(String.class).single();
    }

    private List<String> transitionsOf(String runId) {
        return db.sql("""
                SELECT CONCAT(COALESCE(from_status, '<null>'), '->', to_status)
                  FROM run_status_history WHERE run_id = :id ORDER BY id
                """).param("id", runId).query(String.class).list();
    }

    private void awaitStatus(String runId, String expected, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (expected.equals(statusOf(runId))) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("run " + runId + " 未在 " + timeoutMs + "ms 内达到 " + expected
                + "，当前状态 " + statusOf(runId));
    }
}
