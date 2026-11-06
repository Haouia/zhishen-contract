package com.contractreview.common;

import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.KnowledgeChunk;
import com.contractreview.python.PythonClient.KnowledgeParseResult;
import com.contractreview.service.KnowledgeService;
import com.contractreview.service.KnowledgeService.SnapshotResult;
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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 幂等记录生命周期集成测试（H3）。
 *
 * <p>不加 {@code @Transactional}：需要真实的事务回滚来验证「业务失败 → 记录 FAILED → 同内容重试成功」。
 * 每次运行使用独立 Testcontainers 数据库，不存在跨测试污染。</p>
 */
@Testcontainers
@SpringBootTest
class IdempotencyIntegrationTest {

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

    @Autowired IdempotencyService idempotencyService;
    @Autowired KnowledgeService knowledgeService;
    @Autowired JdbcClient db;

    @MockitoBean PythonClient pythonClient;

    @Test
    void 失败记录允许同摘要重新领取完成后命中复用() {
        String scope = "CREATE_REVIEW";
        String key = UUID.randomUUID().toString();
        String digest = "a".repeat(64);

        IdempotencyService.Claim first = idempotencyService.claimOrCreate(
                scope, key, digest, "agent_run", "res-1");
        assertThat(first.existed()).isFalse();

        assertThat(idempotencyService.markFailed(scope, key)).isEqualTo(1);

        IdempotencyService.Claim retry = idempotencyService.claimOrCreate(
                scope, key, digest, "agent_run", "res-2");
        assertThat(retry.existed()).isFalse();
        assertThat(retry.resourceId()).isEqualTo("res-2");
        assertThat(retry.state()).isEqualTo("IN_PROGRESS");

        assertThat(idempotencyService.complete(scope, key, "res-2")).isEqualTo(1);

        IdempotencyService.Claim done = idempotencyService.claimOrCreate(
                scope, key, digest, "agent_run", "res-3");
        assertThat(done.existed()).isTrue();
        assertThat(done.resourceId()).isEqualTo("res-2");
        assertThat(done.state()).isEqualTo("COMPLETED");
    }

    @Test
    void 导入快照业务失败后同内容重试成功() {
        String sourceCode = "src-retry";
        knowledgeService.registerSource(sourceCode, "法规R", "LAW", "机关", "中国大陆", "MANUAL_IMPORT");
        String content = "第一条 内容甲。";
        String sha = "e".repeat(64);

        // 第一次：重复 chunk_id 触发 uk_kc_snapshot_chunk 唯一键冲突 → 事务回滚 → 幂等记录 FAILED
        when(pythonClient.parseKnowledgeText(anyString(), anyString(), anyString())).thenReturn(
                new KnowledgeParseResult("法规R", content, sha, List.of(
                        new KnowledgeChunk("c0001", "第一条 内容甲。", 0, 8, "ARTICLE", "第一条"),
                        new KnowledgeChunk("c0001", "第二条 内容乙。", 9, 17, "ARTICLE", "第二条"))));

        assertThatThrownBy(() -> knowledgeService.importSnapshot(sourceCode, null, content,
                "LAW", "MANUAL_IMPORT", "UNKNOWN", null, "机关", null, null, null, null))
                .isInstanceOf(RuntimeException.class);

        assertThat(stateOf("IMPORT_KNOWLEDGE_SNAPSHOT", sha)).isEqualTo("FAILED");

        // 第二次：合法切分、同一 content_sha256 → FAILED 记录被重新领取并成功落库
        when(pythonClient.parseKnowledgeText(anyString(), anyString(), anyString())).thenReturn(
                new KnowledgeParseResult("法规R", content, sha, List.of(
                        new KnowledgeChunk("c0001", "第一条 内容甲。", 0, 8, "ARTICLE", "第一条"))));

        SnapshotResult retried = knowledgeService.importSnapshot(sourceCode, null, content,
                "LAW", "MANUAL_IMPORT", "UNKNOWN", null, "机关", null, null, null, null);

        assertThat(retried.publishStatus()).isEqualTo("PENDING_VERIFICATION");
        assertThat(retried.chunkCount()).isEqualTo(1);
        assertThat(stateOf("IMPORT_KNOWLEDGE_SNAPSHOT", sha)).isEqualTo("COMPLETED");

        // 第三次：同内容再次导入 → 幂等命中，复用同一快照
        assertThatCode(() -> {
            SnapshotResult reused = knowledgeService.importSnapshot(sourceCode, null, content,
                    "LAW", "MANUAL_IMPORT", "UNKNOWN", null, "机关", null, null, null, null);
            assertThat(reused.snapshotId()).isEqualTo(retried.snapshotId());
        }).doesNotThrowAnyException();
    }

    private String stateOf(String scope, String key) {
        return db.sql("""
                SELECT state FROM idempotency_record
                 WHERE scope = :scope AND idempotency_key = :key
                """).param("scope", scope).param("key", key).query(String.class).single();
    }
}
