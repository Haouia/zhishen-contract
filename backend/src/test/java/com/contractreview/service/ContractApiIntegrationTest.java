package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.api.rest.contracts.ContractController;
import com.contractreview.python.PythonClient;
import com.contractreview.service.ImportService.ImportResult;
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

import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 合同业务 API 集成测试（T2.8，Testcontainers MySQL）：
 * 粘贴导入逐字快照、确认幂等、查询、文件导入（mock Python parse）。
 */
@Testcontainers
@SpringBootTest
@Transactional
class ContractApiIntegrationTest {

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

    @Autowired ImportService importService;
    @Autowired ContractService contractService;
    @Autowired ApprovalService approvalService;
    @Autowired JdbcClient db;
    @Autowired ContractController contractController;

    @MockitoBean PythonClient pythonClient;

    @Test
    void 确认和导出拒绝其他合同的版本且不写入() {
        ImportResult a = importService.importFromPaste("归属检查合同甲。");
        ImportResult b = importService.importFromPaste("归属检查合同乙。");
        assertThatThrownBy(() -> contractController.confirm(b.contractId(), a.versionId(),
                new ContractController.ConfirmationRequest("CONTENT", null, null, null, "tester", null)))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode()).isEqualTo(ErrorCode.NOT_FOUND));
        assertThatThrownBy(() -> contractController.export(b.contractId(), a.versionId(),
                new ContractController.ExportRequest("tester")))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode()).isEqualTo(ErrorCode.NOT_FOUND));
        assertThat((List<?>) contractService.getVersion(a.contractId(), a.versionId()).get("confirmations")).isEmpty();
        assertThat(db.sql("SELECT COUNT(*) FROM contract_export WHERE contract_version_id = :id")
                .param("id", a.versionId()).query(Integer.class).single()).isZero();
    }

    @Test
    void 粘贴导入逐字快照并按行切块() {
        String raw = "付款条件：30 日内支付。\n\n交付范围：见附件。";
        ImportResult r = importService.importFromPaste(raw);

        Map<String, Object> contract = contractService.getContract(r.contractId());
        assertThat(contract.get("title")).isEqualTo("粘贴文本");
        assertThat(contract.get("currentVersionId")).isEqualTo(r.versionId());
        assertThat((List<?>) contract.get("versions")).hasSize(1);

        Map<String, Object> version = contractService.getVersion(r.contractId(), r.versionId());
        assertThat(version.get("sourceKind")).isEqualTo("PASTED_TEXT");
        assertThat(version.get("sourceFormat")).isEqualTo("TEXT");
        List<?> blocks = (List<?>) version.get("blocks");
        assertThat(blocks).hasSize(2);
        assertThat(((Map<?, ?>) blocks.get(0)).get("id")).isEqualTo("p0001");

        // 逐字快照：raw_text_snapshot 保留原始空白，与规范化正文区分
        String snapshot = db.sql(
                "SELECT raw_text_snapshot FROM contract_version_source WHERE contract_version_id = :v")
                .param("v", r.versionId()).query(String.class).single();
        assertThat(snapshot).isEqualTo(raw);
    }

    @Test
    void 版本不属于该合同时返回NOT_FOUND() {
        ImportResult a = importService.importFromPaste("合同甲：付款条件。");
        ImportResult b = importService.importFromPaste("合同乙：交付范围。");

        assertThatThrownBy(() -> contractService.getVersion(a.contractId(), b.versionId()))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    void 确认CONTENT与PARTY且幂等() {
        ImportResult r = importService.importFromPaste("付款条件：30 日内支付。");

        Map<String, Object> c1 = approvalService.confirm(r.versionId(), "CONTENT",
                null, null, null, "tester", null);
        assertThat(c1.get("confirmationType")).isEqualTo("CONTENT");
        assertThat(c1.get("partyName")).isNull();

        // 幂等：同版本同类型返回已有
        Map<String, Object> c2 = approvalService.confirm(r.versionId(), "CONTENT",
                null, null, null, "tester", null);
        assertThat(c2.get("id")).isEqualTo(c1.get("id"));

        Map<String, Object> p = approvalService.confirm(r.versionId(), "PARTY",
                "示例科技有限公司", "SERVICE_PROVIDER", null, "tester", null);
        assertThat(p.get("partyRole")).isEqualTo("SERVICE_PROVIDER");

        Map<String, Object> version = contractService.getVersion(r.contractId(), r.versionId());
        assertThat((List<?>) version.get("confirmations")).hasSize(2);
    }

    @Test
    void 确认非法载荷被拒() {
        ImportResult r = importService.importFromPaste("付款条件：30 日内支付。");
        assertThatThrownBy(() -> approvalService.confirm(r.versionId(), "CONTENT",
                "x", null, null, "tester", null))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
        assertThatThrownBy(() -> approvalService.confirm(r.versionId(), "PARTY",
                null, null, null, "tester", null))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
    }

    @Test
    void 文件导入经Python解析并映射块位置() {
        PythonClient.ParseResult parsed = new PythonClient.ParseResult("dev.docx", "docx", List.of(
                new PythonClient.Block("p0001", "技术服务合同。", "正文段落 1", null),
                new PythonClient.Block("p0002", "付款条件：30 日内支付。", "正文段落 2", null)),
                "a".repeat(64), List.of("警告一"));
        when(pythonClient.parse(eq("dev.docx"), anyString())).thenReturn(parsed);

        ImportResult r = importService.importFromFile("dev.docx",
                Base64.getEncoder().encodeToString("dummy".getBytes()));

        Map<String, Object> version = contractService.getVersion(r.contractId(), r.versionId());
        assertThat(version.get("sourceKind")).isEqualTo("FILE");
        assertThat(version.get("sourceFormat")).isEqualTo("DOCX");
        assertThat((List<?>) version.get("blocks")).hasSize(2);

        // locator 映射：source 字符串 → locator_type + docx_paragraph_no
        String locator = db.sql(
                "SELECT locator_type FROM contract_block WHERE contract_version_id = :v AND block_id = 'p0001'")
                .param("v", r.versionId()).query(String.class).single();
        assertThat(locator).isEqualTo("DOCX_BODY");
    }
}
