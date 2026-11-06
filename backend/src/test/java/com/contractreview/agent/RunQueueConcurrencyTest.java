package com.contractreview.agent;

import com.contractreview.persistence.RunRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 入队序号并发唯一性测试（M11）。
 *
 * <p>验证 V4 序列表方案：并发事务各自 {@code UPDATE agent_run_sequence SET
 * next_value = LAST_INSERT_ID(next_value + 1)}，行锁串行化，queue_position 全局唯一单调。
 * 不复用类级 {@code @Transactional}（那会让并发线程 join 同一测试事务），改用
 * {@link TransactionTemplate} 为每个线程开独立事务。</p>
 */
@Testcontainers
@SpringBootTest
class RunQueueConcurrencyTest {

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

    @Autowired RunRepository runRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcClient db;

    @Test
    void 并发插入的queuePosition全局唯一() throws Exception {
        int n = 20;
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> tx.execute(status -> {
                    String id = UUID.randomUUID().toString();
                    runRepository.insertRun(id, "QUESTION", "OFFLINE",
                            null, BOOTSTRAP_KB, null, null, "offline-dummy",
                            LocalDate.now(), "e".repeat(64));
                    return id;
                })));
            }
            List<String> ids = new ArrayList<>();
            for (Future<String> f : futures) {
                ids.add(f.get());
            }

            Integer total = db.sql("""
                    SELECT COUNT(*) FROM agent_run
                     WHERE id IN (:ids)
                    """).param("ids", ids).query(Integer.class).single();
            Integer distinct = db.sql("""
                    SELECT COUNT(DISTINCT queue_position) FROM agent_run
                     WHERE id IN (:ids)
                    """).param("ids", ids).query(Integer.class).single();

            assertThat(total).isEqualTo(n);
            assertThat(distinct).isEqualTo(n);
        } finally {
            pool.shutdownNow();
        }
    }
}
