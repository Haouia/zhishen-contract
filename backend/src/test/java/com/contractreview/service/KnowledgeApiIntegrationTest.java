package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.KnowledgeChunk;
import com.contractreview.python.PythonClient.KnowledgeParseResult;
import com.contractreview.service.KnowledgeService.SnapshotResult;
import com.contractreview.service.KnowledgeService.VersionResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.ResourceAccessException;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 知识业务 API 集成测试（T3.2，Testcontainers MySQL）：
 * 来源登记、快照导入（mock Python 切分）、幂等、发布状态流转。
 */
@Testcontainers
@SpringBootTest
@Transactional
class KnowledgeApiIntegrationTest {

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

    @Autowired KnowledgeService knowledgeService;
    @Autowired JdbcClient db;

    @MockitoBean PythonClient pythonClient;

    private static final String SHA = "c".repeat(64);

    private void mockParse(String title, String content, String sha, List<KnowledgeChunk> chunks) {
        when(pythonClient.parseKnowledgeText(anyString(), anyString(), anyString()))
                .thenReturn(new KnowledgeParseResult(title, content, sha, chunks));
    }

    @Test
    void 登记来源并拒绝重复编码() {
        KnowledgeService.SourceResult src = knowledgeService.registerSource("labor-law-2024",
                "中华人民共和国劳动合同法", "LAW", "全国人大常委会", "中国大陆", "MANUAL_IMPORT");
        assertThat(src.sourceId()).isNotBlank();

        assertThatThrownBy(() -> knowledgeService.registerSource("labor-law-2024",
                "重复", "LAW", null, "中国大陆", "MANUAL_IMPORT"))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.CONFLICT));
    }

    @Test
    void 导入快照生成chunk草案且默认待核验() {
        knowledgeService.registerSource("labor-law-2024", "劳动合同法", "LAW",
                "全国人大常委会", "中国大陆", "MANUAL_IMPORT");
        mockParse("劳动合同法", "第一条 为了……\n第二条 本法所称……", SHA, List.of(
                new KnowledgeChunk("c0001", "第一条 为了……", 0, 7, "ARTICLE", "第一条"),
                new KnowledgeChunk("c0002", "第二条 本法所称……", 8, 16, "ARTICLE", "第二条")));

        SnapshotResult r = knowledgeService.importSnapshot("labor-law-2024", null,
                "第一条 为了……\n第二条 本法所称……", "LAW", "MANUAL_IMPORT",
                "UNKNOWN", null, "全国人大常委会", null, null, null, null);

        assertThat(r.publishStatus()).isEqualTo("PENDING_VERIFICATION");
        assertThat(r.chunkCount()).isEqualTo(2);
        assertThat(r.revisionNo()).isEqualTo(1);

        Map<String, Object> detail = knowledgeService.getSnapshot(r.snapshotId());
        assertThat(detail.get("publishStatus")).isEqualTo("PENDING_VERIFICATION");
        assertThat((List<?>) detail.get("chunks")).hasSize(2);
    }

    @Test
    void 导入同内容幂等复用同一快照() {
        knowledgeService.registerSource("labor-law-2024", "劳动合同法", "LAW",
                "全国人大常委会", "中国大陆", "MANUAL_IMPORT");
        mockParse("劳动合同法", "第一条 内容甲。", SHA,
                List.of(new KnowledgeChunk("c0001", "第一条 内容甲。", 0, 8, "ARTICLE", "第一条")));

        SnapshotResult first = knowledgeService.importSnapshot("labor-law-2024", null,
                "第一条 内容甲。", "LAW", "MANUAL_IMPORT", "UNKNOWN", null,
                "全国人大常委会", null, null, null, null);
        SnapshotResult second = knowledgeService.importSnapshot("labor-law-2024", null,
                "第一条 内容甲。", "LAW", "MANUAL_IMPORT", "UNKNOWN", null,
                "全国人大常委会", null, null, null, null);

        assertThat(second.snapshotId()).isEqualTo(first.snapshotId());
        assertThat(second.revisionNo()).isEqualTo(first.revisionNo());
    }

    @Test
    void 提交核验通过并绑定知识库版本() {
        knowledgeService.registerSource("labor-law-2024", "劳动合同法", "LAW",
                "全国人大常委会", "中国大陆", "MANUAL_IMPORT");
        mockParse("劳动合同法", "第一条 内容甲。", SHA,
                List.of(new KnowledgeChunk("c0001", "第一条 内容甲。", 0, 8, "ARTICLE", "第一条")));
        SnapshotResult imported = knowledgeService.importSnapshot("labor-law-2024", null,
                "第一条 内容甲。", "LAW", "MANUAL_IMPORT", "UNKNOWN", null,
                "全国人大常委会", null, null, null, null);

        knowledgeService.submitSnapshot(imported.snapshotId(), "tester");
        assertThatThrownBy(() -> knowledgeService.approveSnapshot(imported.snapshotId(),
                "cccccccc-0000-4000-8000-000000000001", "tester"))
                .isInstanceOf(ConflictException.class);
        assertThat(knowledgeService.getSnapshot(imported.snapshotId()).get("publishStatus"))
                .isEqualTo("PENDING_REVIEW");
        VersionResult version = knowledgeService.createVersion("kb-v1", null, null, null, null,
                null, null);
        SnapshotResult approved = knowledgeService.approveSnapshot(imported.snapshotId(),
                version.versionId(), "tester");

        assertThat(approved.publishStatus()).isEqualTo("PUBLISHED");
        Map<String, Object> detail = knowledgeService.getSnapshot(imported.snapshotId());
        assertThat(detail.get("publishStatus")).isEqualTo("PUBLISHED");
        assertThat(detail.get("publishedKbVersionId")).isEqualTo(version.versionId());
        assertThat((List<?>) knowledgeService.getVersion(version.versionId()).get("items")).hasSize(1);
    }

    @Test
    void 列表端点返回已登记来源快照与版本() {
        knowledgeService.registerSource("labor-law-2024", "劳动合同法", "LAW",
                "全国人大常委会", "中国大陆", "MANUAL_IMPORT");
        mockParse("劳动合同法", "第一条 内容甲。", SHA,
                List.of(new KnowledgeChunk("c0001", "第一条 内容甲。", 0, 8, "ARTICLE", "第一条")));
        SnapshotResult imported = knowledgeService.importSnapshot("labor-law-2024", null,
                "第一条 内容甲。", "LAW", "MANUAL_IMPORT", "UNKNOWN", null,
                "全国人大常委会", null, null, null, null);
        knowledgeService.submitSnapshot(imported.snapshotId(), "tester");
        knowledgeService.createVersion("kb-v1", null, null, null, null, null, null);

        assertThat(knowledgeService.listSources(200)).hasSize(1);
        assertThat(knowledgeService.listSnapshots(200)).singleElement()
                .satisfies(m -> {
                    assertThat(m.get("sourceCode")).isEqualTo("labor-law-2024");
                    assertThat(m.get("publishStatus")).isEqualTo("PENDING_REVIEW");
                });
        assertThat(knowledgeService.listVersions()).anySatisfy(m ->
                assertThat(m.get("versionLabel")).isEqualTo("kb-v1"));
    }

    @Test
    void 拒绝必写原因且状态流转() {
        knowledgeService.registerSource("labor-law-2024", "劳动合同法", "LAW",
                "全国人大常委会", "中国大陆", "MANUAL_IMPORT");
        mockParse("劳动合同法", "第一条 内容甲。", SHA,
                List.of(new KnowledgeChunk("c0001", "第一条 内容甲。", 0, 8, "ARTICLE", "第一条")));
        SnapshotResult imported = knowledgeService.importSnapshot("labor-law-2024", null,
                "第一条 内容甲。", "LAW", "MANUAL_IMPORT", "UNKNOWN", null,
                "全国人大常委会", null, null, null, null);

        assertThatThrownBy(() -> knowledgeService.rejectSnapshot(imported.snapshotId(),
                "tester", null))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.VALIDATION_ERROR));

        SnapshotResult rejected = knowledgeService.rejectSnapshot(imported.snapshotId(),
                "tester", "内容不完整");
        assertThat(rejected.publishStatus()).isEqualTo("REJECTED");

        Map<String, Object> detail = knowledgeService.getSnapshot(imported.snapshotId());
        assertThat(detail.get("rejectionReason")).isEqualTo("内容不完整");
        assertThat(detail.get("rejectedBy")).isEqualTo("tester");
    }

    @Test
    void 构建验证切换全流程() {
        knowledgeService.registerSource("src-a", "法规A", "LAW", "机关", "中国大陆", "MANUAL_IMPORT");
        // 每次 import 不同内容 → 不同 content_sha256 → 三个快照
        when(pythonClient.parseKnowledgeText(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            String content = inv.getArgument(1);
            String sha = String.format("%064x", (long) content.hashCode() & 0xffffffffL);
            return new KnowledgeParseResult(inv.getArgument(0), content, sha,
                    List.of(new KnowledgeChunk("c0001", content, 0, content.length(),
                            "ARTICLE", "第一条")));
        });

        SnapshotResult s1 = importSnapshot("src-a", "内容甲");
        SnapshotResult s2 = importSnapshot("src-a", "内容乙");
        SnapshotResult s3 = importSnapshot("src-a", "内容丙");
        knowledgeService.submitSnapshot(s1.snapshotId(), "tester");
        knowledgeService.submitSnapshot(s2.snapshotId(), "tester");
        knowledgeService.submitSnapshot(s3.snapshotId(), "tester");

        VersionResult version = knowledgeService.createVersion("kb-v1", null, null, null, null,
                List.of(s1.snapshotId(), s2.snapshotId(), s3.snapshotId()), "tester");

        when(pythonClient.kbBuild(anyString(), anyString(), anyString(), anyString(), anyList()))
                .thenReturn(new PythonClient.KbBuildResult("kb-kb-v1-b-v1", 3, false, "BAAI/bge-small-zh-v1.5", "bge-small-zh-v1.5"));
        when(pythonClient.kbValidate(anyString(), anyString(), anyList()))
                .thenReturn(new PythonClient.KbValidateResult("PASSED", "{\"checked\":3,\"matched\":3}"));

        KnowledgeService.VersionResult built = knowledgeService.buildVersion(version.versionId());
        assertThat(built.status()).isEqualTo("VALIDATED");

        KnowledgeService.VersionResult active = knowledgeService.activateVersion(version.versionId(), "tester");
        assertThat(active.status()).isEqualTo("ACTIVE");

        Map<String, Object> detail = knowledgeService.getVersion(version.versionId());
        assertThat(detail.get("status")).isEqualTo("ACTIVE");
        assertThat(detail.get("snapshotCount")).isEqualTo(3);
        assertThat(detail.get("chunkCount")).isEqualTo(3);
        assertThat((List<?>) detail.get("items")).hasSize(3);
    }

    @Test
    void 索引验证异常时版本标记FAILED而非卡在BUILDING() {
        knowledgeService.registerSource("src-a", "法规A", "LAW", "机关", "中国大陆", "MANUAL_IMPORT");
        when(pythonClient.parseKnowledgeText(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            String content = inv.getArgument(1);
            String sha = String.format("%064x", (long) content.hashCode() & 0xffffffffL);
            return new KnowledgeParseResult(inv.getArgument(0), content, sha,
                    List.of(new KnowledgeChunk("c0001", content, 0, content.length(),
                            "ARTICLE", "第一条")));
        });
        SnapshotResult snapshot = importSnapshot("src-a", "付款条件三十日内支付");
        knowledgeService.submitSnapshot(snapshot.snapshotId(), "tester");
        VersionResult version = knowledgeService.createVersion("kb-v1", null, null, null, null,
                List.of(snapshot.snapshotId()), "tester");

        when(pythonClient.kbBuild(anyString(), anyString(), anyString(), anyString(), anyList()))
                .thenReturn(new PythonClient.KbBuildResult("kb-kb-v1-b-v1", 1, false, "BAAI/bge-small-zh-v1.5", "bge-small-zh-v1.5"));
        // Python 不可达（rest 客户端抛 ResourceAccessException，属 RuntimeException）
        when(pythonClient.kbValidate(anyString(), anyString(), anyList()))
                .thenThrow(new org.springframework.web.client.ResourceAccessException("Python 服务不可达"));

        assertThatThrownBy(() -> knowledgeService.buildVersion(version.versionId()))
                .isInstanceOf(org.springframework.web.client.ResourceAccessException.class);

        // 版本必须落入 FAILED 终态，而不是永久停留在 BUILDING
        assertThat(knowledgeService.getVersion(version.versionId()).get("status")).isEqualTo("FAILED");
        String reason = db.sql("SELECT failure_reason FROM knowledge_base_version WHERE id = :id")
                .param("id", version.versionId())
                .query(String.class)
                .single();
        assertThat(reason).contains("索引验证失败");
    }

    private SnapshotResult importSnapshot(String sourceCode, String content) {
        return knowledgeService.importSnapshot(sourceCode, null, content, "LAW", "MANUAL_IMPORT",
                "UNKNOWN", null, "机关", null, null, null, null);
    }

    @Test
    void 构建中断后可重试原版本并复用既有已发布快照() {
        knowledgeService.registerSource("src-a", "法规A", "LAW", "机关", "中国大陆", "MANUAL_IMPORT");
        String content = "第一条 验收标准需明确";
        mockParse("法规A", content, SHA, List.of(new KnowledgeChunk("c0001", content, 0,
                content.length(), "ARTICLE", "第一条")));
        SnapshotResult snapshot = importSnapshot("src-a", content);
        knowledgeService.submitSnapshot(snapshot.snapshotId(), "tester");
        VersionResult original = knowledgeService.createVersion("kb-original", null, null, null, null,
                List.of(snapshot.snapshotId()), "tester");
        VersionResult version = knowledgeService.createVersion("kb-rebuilt", null, null, null, null,
                List.of(snapshot.snapshotId()), "tester");
        assertThat(knowledgeService.getSnapshot(snapshot.snapshotId()).get("publishedKbVersionId"))
                .isEqualTo(original.versionId());

        db.sql("UPDATE knowledge_base_version SET status = 'BUILDING' WHERE id = :id")
                .param("id", original.versionId()).update();
        knowledgeService.recoverInterruptedBuilds();
        assertThat(knowledgeService.getVersion(original.versionId()).get("status")).isEqualTo("FAILED");
        assertThat(knowledgeService.getVersion(version.versionId()).get("status")).isEqualTo("DRAFT");

        when(pythonClient.kbBuild(anyString(), anyString(), anyString(), anyString(), anyList()))
                .thenThrow(new ResourceAccessException("Python 服务不可达"))
                .thenReturn(new PythonClient.KbBuildResult("kb-rebuilt", 1, false, "model", "v1"));
        when(pythonClient.kbValidate(anyString(), anyString(), anyList()))
                .thenReturn(new PythonClient.KbValidateResult("PASSED", "{}"));

        assertThatThrownBy(() -> knowledgeService.buildVersion(version.versionId()))
                .isInstanceOf(ResourceAccessException.class);
        assertThat(knowledgeService.getVersion(version.versionId()).get("status")).isEqualTo("FAILED");
        assertThat(knowledgeService.buildVersion(version.versionId()).status()).isEqualTo("VALIDATED");
        assertThat(knowledgeService.buildVersion(original.versionId()).status()).isEqualTo("VALIDATED");
    }

    @Test
    void 知识检索反查补全命中详情() {
        knowledgeService.registerSource("src-a", "法规A", "LAW", "机关", "中国大陆", "MANUAL_IMPORT");
        when(pythonClient.parseKnowledgeText(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            String content = inv.getArgument(1);
            String sha = String.format("%064x", (long) content.hashCode() & 0xffffffffL);
            return new KnowledgeParseResult(inv.getArgument(0), content, sha,
                    List.of(new KnowledgeChunk("c0001", content, 0, content.length(),
                            "ARTICLE", "第一条")));
        });
        SnapshotResult snapshot = importSnapshot("src-a", "付款条件三十日内支付");
        knowledgeService.submitSnapshot(snapshot.snapshotId(), "tester");

        VersionResult version = knowledgeService.createVersion("kb-v1", null, null, null, null,
                List.of(snapshot.snapshotId()), "tester");
        when(pythonClient.kbBuild(anyString(), anyString(), anyString(), anyString(), anyList()))
                .thenReturn(new PythonClient.KbBuildResult("kb-kb-v1-b-v1", 1, false, "BAAI/bge-small-zh-v1.5", "bge-small-zh-v1.5"));
        when(pythonClient.kbValidate(anyString(), anyString(), anyList()))
                .thenReturn(new PythonClient.KbValidateResult("PASSED", "{\"checked\":1,\"matched\":1}"));
        knowledgeService.buildVersion(version.versionId());
        knowledgeService.activateVersion(version.versionId(), "tester");

        when(pythonClient.retrieve(eq("付款"), eq("kb"), anyString(), anyList(), anyInt()))
                .thenReturn(new PythonClient.RetrieveResponse(
                        List.of(new PythonClient.RetrieveHit(snapshot.snapshotId() + ":c0001", 0.016)),
                        false));

        Map<String, Object> result = knowledgeService.retrieveKb("付款", version.versionId(), 5);
        assertThat(result.get("degraded")).isEqualTo(false);
        List<?> hits = (List<?>) result.get("hits");
        assertThat(hits).hasSize(1);
        Map<?, ?> hit = (Map<?, ?>) hits.get(0);
        assertThat(hit.get("chunkId")).isEqualTo("c0001");
        assertThat(hit.get("text")).isEqualTo("付款条件三十日内支付");
        assertThat(hit.get("sourceType")).isEqualTo("LAW");
        assertThat(hit.get("articleNo")).isEqualTo("第一条");
    }

    @Test
    void 构建后记录实际加载模型与降级标识() {
        knowledgeService.registerSource("src-a", "法规A", "LAW", "机关", "中国大陆", "MANUAL_IMPORT");
        when(pythonClient.parseKnowledgeText(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            String content = inv.getArgument(1);
            String sha = String.format("%064x", (long) content.hashCode() & 0xffffffffL);
            return new KnowledgeParseResult(inv.getArgument(0), content, sha,
                    List.of(new KnowledgeChunk("c0001", content, 0, content.length(),
                            "ARTICLE", "第一条")));
        });
        SnapshotResult snapshot = importSnapshot("src-a", "付款条件三十日内支付");
        knowledgeService.submitSnapshot(snapshot.snapshotId(), "tester");
        // M2-2：客户端创建时传入占位模型，构建后必须以 Python 实际加载为准（不信任客户端传值）
        VersionResult version = knowledgeService.createVersion("kb-v1", "placeholder-model",
                "placeholder-v", null, null, List.of(snapshot.snapshotId()), "tester");

        when(pythonClient.kbBuild(anyString(), anyString(), anyString(), anyString(), anyList()))
                .thenReturn(new PythonClient.KbBuildResult("kb-kb-v1-b-v1", 1, true,
                        "BAAI/bge-small-zh-v1.5", "char-count-fallback-64"));
        when(pythonClient.kbValidate(anyString(), anyString(), anyList()))
                .thenReturn(new PythonClient.KbValidateResult("PASSED", "{\"checked\":1,\"matched\":1}"));

        knowledgeService.buildVersion(version.versionId());

        Map<String, Object> detail = knowledgeService.getVersion(version.versionId());
        assertThat(detail.get("embeddingModel")).isEqualTo("BAAI/bge-small-zh-v1.5");
        assertThat(detail.get("embeddingModelVersion")).isEqualTo("char-count-fallback-64");
        assertThat(detail.get("indexDegraded")).isEqualTo(true);
    }
}
