package com.contractreview.service;

import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.KnowledgeChunk;
import com.contractreview.python.PythonClient.KnowledgeParseResult;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 来源监测测试（M3-3，模拟 official_source_check）。
 *
 * <p>NO_CHANGE / FAILED（未配置抓取规则、未关联知识来源）三路；模拟变化生成
 * {@code PENDING_VERIFICATION} 快照但不自动发布，旧 ACTIVE 版本保持不变。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class SourceMonitorTest {

    private static final String FAIL_SOURCE = "55555555-0000-4000-8000-000000000001";
    private static final String OK_SOURCE = "55555555-0000-4000-8000-000000000002";
    private static final String KNOWLEDGE_SOURCE = "55555555-0000-4000-8000-000000000003";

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

    @Autowired SourceMonitorService sourceMonitorService;
    @Autowired JdbcClient db;

    @MockitoBean PythonClient pythonClient;

    @BeforeEach
    void seed() {
        // V7 迁移把 M5 官方网页来源（gov-cn/court-cn/npc-flk/moj-cn）置为 is_enabled=1，
        // 它们未关联 knowledge_source → runSourceChecks 记为 FAILED，且在 batch-size=5 时
        // 先填满批次，使本测试自种的 FAIL_SOURCE 排不到。先禁用参考来源，隔离测试数据。
        db.sql("UPDATE official_source_registry SET is_enabled = 0").update();
        insertRegistry(FAIL_SOURCE, "mon-fail", "mon-fail.example", "https://mon-fail.example/", null);
        insertRegistry(OK_SOURCE, "mon-ok", "mon-ok.example", "https://mon-ok.example/", "/content/*");
        // FAIL_SOURCE 关联知识来源但未配置抓取规则 → FAILED（未配置抓取规则）
        db.sql("""
                INSERT INTO knowledge_source
                    (id, source_code, title, source_type, jurisdiction, source_origin,
                     official_source_id, is_enabled)
                VALUES (:id, 'law-fail', '失败来源法规', 'LAW', '中国大陆', 'MANUAL_IMPORT', :officialId, 1)
                """)
                .param("id", UUID.randomUUID().toString()).param("officialId", FAIL_SOURCE).update();
        // OK_SOURCE 关联知识来源且配置抓取规则 → NO_CHANGE
        db.sql("""
                INSERT INTO knowledge_source
                    (id, source_code, title, source_type, jurisdiction, source_origin,
                     official_source_id, is_enabled)
                VALUES (:id, 'law-mon', '示例法规', 'LAW', '中国大陆', 'MANUAL_IMPORT', :officialId, 1)
                """)
                .param("id", KNOWLEDGE_SOURCE).param("officialId", OK_SOURCE).update();

        when(pythonClient.parseKnowledgeText(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            String content = inv.getArgument(1);
            String sha = String.format("%064x", (long) content.hashCode() & 0xffffffffL);
            return new KnowledgeParseResult(inv.getArgument(0), content, sha,
                    List.of(new KnowledgeChunk("c0001", content, 0, content.length(),
                            "ARTICLE", "第一条")));
        });
    }

    private void insertRegistry(String id, String code, String domain, String baseUrl, String path) {
        db.sql("""
                INSERT INTO official_source_registry
                    (id, source_code, name, domain, base_url, allowed_path_pattern,
                     issuing_authority, is_enabled, check_interval_hours)
                VALUES (:id, :code, :code, :domain, :baseUrl, :path, '机关', 1, 24)
                """)
                .param("id", id).param("code", code).param("domain", domain)
                .param("baseUrl", baseUrl).param("path", path, java.sql.Types.VARCHAR).update();
    }

    @Test
    void 来源监测三路记录NO_CHANGE与FAILED() {
        Map<String, Object> r = sourceMonitorService.runSourceChecks();
        assertThat(r.get("simulated")).isEqualTo(true);
        assertThat(r.get("noChange")).isEqualTo(1);
        assertThat(r.get("failed")).isEqualTo(1);
        // FAILED 来源记录错误并更新时间
        String error = db.sql("SELECT last_error FROM official_source_registry WHERE id = :id")
                .param("id", FAIL_SOURCE).query(String.class).single();
        assertThat(error).contains("未配置抓取规则");
    }

    @Test
    void 模拟变化生成待核验快照且不自动发布() {
        Map<String, Object> r = sourceMonitorService.simulateSourceChange("law-mon",
                "第一条 新的法规内容示例。");
        assertThat(r.get("status")).isEqualTo("CHANGED");
        assertThat(r.get("publishStatus")).isEqualTo("PENDING_VERIFICATION");
        String snapshotId = (String) r.get("snapshotId");

        // 检查记录为 CHANGED 且绑定新快照
        Integer changedCount = db.sql("""
                SELECT COUNT(*) FROM official_source_check
                 WHERE status = 'CHANGED' AND snapshot_id = :snapshotId
                """).param("snapshotId", snapshotId).query(Integer.class).single();
        assertThat(changedCount).isEqualTo(1);

        // 不自动发布：旧 ACTIVE 知识库版本保持不变（仍为引导空版本）
        String activeKb = db.sql("SELECT id FROM knowledge_base_version WHERE status = 'ACTIVE' LIMIT 1")
                .query(String.class).single();
        assertThat(activeKb).isEqualTo("cccccccc-0000-4000-8000-000000000001");
    }

    @Test
    void 模拟变化未关联登记来源被拒() {
        // 新建无官方来源登记的知识来源
        String id = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO knowledge_source
                    (id, source_code, title, source_type, jurisdiction, source_origin, is_enabled)
                VALUES (:id, 'law-orphan', '孤儿来源', 'LAW', '中国大陆', 'MANUAL_IMPORT', 1)
                """).param("id", id).update();
        com.contractreview.common.ConflictException e = null;
        try {
            sourceMonitorService.simulateSourceChange("law-orphan", "第一条 内容");
        } catch (com.contractreview.common.ConflictException ex) {
            e = ex;
        }
        assertThat(e).isNotNull();
        assertThat(e.getMessage()).contains("未关联官方来源登记");
    }
}
