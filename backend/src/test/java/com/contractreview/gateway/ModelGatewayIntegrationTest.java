package com.contractreview.gateway;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.model.ChatModelAdapter;
import com.contractreview.model.SampleBindingService;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.agent.RunLimits;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 模型网关集成测试（Testcontainers MySQL）：离线替身四步脚本 + 样本绑定 + 去重/冲突。
 *
 * <p>测试内直接落 contract/contract_version/contract_block/agent_run 数据（T2.8 导入
 * 链尚未实现），然后走 ModelGatewayService.call 验证网关语义。每个方法在事务内运行并回滚。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class ModelGatewayIntegrationTest {

    private static final String DEV01_SHA = "8e425ad8a6fcb1170b7342fe001e88fd2b3724090b942b8a241faf07eaf288ad";
    private static final String OFFLINE_DUMMY = "aaaaaaaa-0000-4000-8000-000000000001";
    private static final String ACTIVE_RULE = "bbbbbbbb-0000-4000-8000-000000000001";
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

    @Autowired ModelGatewayService modelGatewayService;
    @Autowired SampleBindingService sampleBindingService;
    @Autowired JdbcClient db;
    @Autowired ExternalCallRepository externalCallRepository;
    @MockitoBean ChatModelAdapter chatModelAdapter;

    private String contractVersionId;

    @Test
    void 补查与后续模型轮次不冲突() {
        String runId = seedRun();
        modelGatewayService.call(runId, 1, messages(), List.of());
        for (String kind : List.of("LEGAL_MCP", "OFFICIAL_WEB")) {
            int step = externalCallRepository.nextStepNo(runId);
            assertThat(step).isGreaterThan(RunLimits.MODEL_ROUNDS);
            externalCallRepository.insertReserved(runId, step, kind, "SIMULATED", "c".repeat(64), "{}");
        }
        assertThat(modelGatewayService.call(runId, 2, messages(), List.of())).containsKey("message");
        assertThat(db.sql("SELECT COUNT(*) FROM external_call WHERE run_id = :id")
                .param("id", runId).query(Integer.class).single()).isEqualTo(4);
    }

    @BeforeEach
    void seedContract() {
        contractVersionId = seedContractVersion(DEV01_SHA);
    }

    private String seedContractVersion(String sha) {
        String versionId = UUID.randomUUID().toString();
        String contractId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO contract (id, title, contract_type, status)
                VALUES (:id, 'dev-01.docx', '技术服务合同', 'ACTIVE')
                """).param("id", contractId).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version)
                VALUES (:id, :contractId, 1, 'FILE', 'DOCX', :text, :sha, :count,
                        'docx-parser', 'v1', 'v1')
                """)
                .param("id", versionId)
                .param("contractId", contractId)
                .param("text", "技术服务合同。付款条件：30 日内支付全部款项。")
                .param("sha", sha)
                .param("count", 30)
                .update();
        insertBlock(versionId, "p0001", 1, "技术服务合同。", 1);
        insertBlock(versionId, "p0002", 2, "甲方：示例科技有限公司。乙方：示例软件有限公司。", 2);
        insertBlock(versionId, "p0003", 3, "付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。", 3);
        return versionId;
    }

    private void insertBlock(String versionId, String blockId, int seqNo, String text, int paragraphNo) {
        db.sql("""
                INSERT INTO contract_block
                    (id, contract_version_id, block_id, seq_no, block_type, text, char_count,
                     locator_type, docx_paragraph_no, locator_json)
                VALUES (:id, :versionId, :blockId, :seqNo, 'PARAGRAPH', :text, :count,
                        'DOCX_BODY', :paragraphNo, JSON_OBJECT())
                """)
                .param("id", UUID.randomUUID().toString())
                .param("versionId", versionId)
                .param("blockId", blockId)
                .param("seqNo", seqNo)
                .param("text", text)
                .param("count", text.length())
                .param("paragraphNo", paragraphNo)
                .update();
    }

    private String seedRun() {
        return seedRun(contractVersionId);
    }

    private String seedRun(String versionId) {
        String runId = UUID.randomUUID().toString();
        db.sql("""
                INSERT INTO agent_run
                    (id, run_type, status, mode, contract_version_id, knowledge_base_version_id,
                     review_rule_version_id, model_profile_id, model_identifier, query_date, request_sha256)
                VALUES (:id, 'REVIEW', 'RUNNING', 'OFFLINE', :contractVersionId, :kb, :rule,
                        :model, 'offline-dummy', :queryDate, :sha)
                """)
                .param("id", runId)
                .param("contractVersionId", versionId)
                .param("kb", BOOTSTRAP_KB)
                .param("rule", ACTIVE_RULE)
                .param("model", OFFLINE_DUMMY)
                .param("queryDate", LocalDate.now())
                .param("sha", "a".repeat(64))
                .update();
        return runId;
    }

    private static List<Map<String, Object>> messages() {
        return List.of(
                Map.of("role", "system", "content", "你是审查助手"),
                Map.of("role", "user", "content", "{\"block_ids\":[\"p0001\",\"p0002\",\"p0003\"]}"));
    }

    private static List<Map<String, Object>> tools() {
        return List.of(Map.of("type", "function", "function", Map.of("name", "get_review_rules")));
    }

    private String seedLiveRun(long limit) {
        String runId = seedRun();
        db.sql("""
                UPDATE agent_run SET mode = 'LIVE', model_identifier = 'deepseek-chat',
                       model_profile_id = 'aaaaaaaa-0000-4000-8000-000000000003'
                 WHERE id = :id
                """).param("id", runId).update();
        db.sql("UPDATE budget_account SET budget_limit_micro = :limit WHERE id = 1")
                .param("limit", limit).update();
        when(chatModelAdapter.maximumCostMicro()).thenReturn(1_000L);
        return runId;
    }

    @Test
    void 零余额时网关不会调用付费模型() {
        String runId = seedLiveRun(0L);
        assertThatThrownBy(() -> modelGatewayService.call(runId, 1, messages(), tools()))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.BUDGET_EXCEEDED));
        verify(chatModelAdapter, never()).call(any(), anyList(), anyList());
    }

    @Test
    void 付费前预留上限且重试不会重复结算() {
        String runId = seedLiveRun(1_000L);
        when(chatModelAdapter.call(any(), anyList(), anyList())).thenAnswer(invocation -> {
            assertThat(db.sql("SELECT reserved_micro FROM budget_account WHERE id = 1")
                    .query(Long.class).single()).isEqualTo(1_000L);
            return Map.of("usage", Map.of("cost_micro", 480L, "cost_known", true));
        });

        modelGatewayService.call(runId, 1, messages(), tools());
        modelGatewayService.call(runId, 1, messages(), tools());

        verify(chatModelAdapter).call(any(), anyList(), anyList());
        assertThat(db.sql("SELECT reserved_micro FROM budget_account WHERE id = 1")
                .query(Long.class).single()).isZero();
        assertThat(db.sql("SELECT spent_micro FROM budget_account WHERE id = 1")
                .query(Long.class).single()).isEqualTo(480L);
    }

    @Test
    void 样本绑定服务加载离线样本() {
        assertThat(sampleBindingService.isBound(DEV01_SHA)).isTrue();
        assertThat(sampleBindingService.reportFor(DEV01_SHA)).isPresent();
    }

    @Test
    void 离线替身四步脚本按步骤返回工具调用() {
        String runId = seedRun();
        String[] expectedTools = {"get_review_rules", "read_contract_blocks", "search_contract", "submit_review"};

        for (int step = 1; step <= 4; step++) {
            Map<String, Object> response = modelGatewayService.call(runId, step, messages(), tools());
            assertThat(response).containsKey("model");
            assertThat(response.get("model")).isEqualTo("offline-script-not-ai");
            Map<?, ?> message = (Map<?, ?>) response.get("message");
            assertThat(message.get("role")).isEqualTo("assistant");
            assertThat(message.get("content")).isNull();
            List<?> toolCalls = (List<?>) message.get("tool_calls");
            assertThat(toolCalls).hasSize(1);
            Map<?, ?> toolCall = (Map<?, ?>) toolCalls.get(0);
            Map<?, ?> function = (Map<?, ?>) toolCall.get("function");
            assertThat(function.get("name")).isEqualTo(expectedTools[step - 1]);
        }
    }

    @Test
    void 同步骤同指纹复用已存响应() {
        String runId = seedRun();
        Map<String, Object> first = modelGatewayService.call(runId, 1, messages(), tools());
        Map<String, Object> second = modelGatewayService.call(runId, 1, messages(), tools());
        assertThat(second).isEqualTo(first);
    }

    @Test
    void 同步骤异指纹拒绝复用() {
        String runId = seedRun();
        modelGatewayService.call(runId, 1, messages(), tools());
        // 换 messages 得到不同指纹
        List<Map<String, Object>> other = List.of(
                Map.of("role", "system", "content", "你是审查助手"),
                Map.of("role", "user", "content", "{\"block_ids\":[\"p0001\"]}"));
        assertThatThrownBy(() -> modelGatewayService.call(runId, 1, other, tools()))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.CALL_CONFLICT));
    }

    @Test
    void 非绑定样本离线审查被拒() {
        String runId = seedRun(seedContractVersion("e".repeat(64)));
        assertThatThrownBy(() -> modelGatewayService.call(runId, 1, messages(), tools()))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.SAMPLE_NOT_BOUND));
    }
}
