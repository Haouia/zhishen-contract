package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.Block;
import com.contractreview.python.PythonClient.ParseResult;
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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 导出失败不交付文件测试（M1-6）。
 *
 * <p>验证导出严格比对闭环：回读解析与确认版本逐块 + SHA-256 一致才 PASSED 并返回
 * dataBase64；任何正文/空白/空块/顺序差异均 FAILED，返回 409 且不交付文件，
 * 但保留导出记录与两端摘要供排查（AC-EXP-002）。</p>
 */
@Testcontainers
@SpringBootTest
@Transactional
class ExportFailureTest {

    private static final String TEXT1 = "甲条款内容。";
    private static final String TEXT2 = "乙条款内容。";
    private static final String FULL_TEXT = TEXT1 + "\n" + TEXT2;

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

    @Autowired ExportService exportService;
    @Autowired RequestFingerprint fingerprint;
    @Autowired JdbcClient db;

    @MockitoBean PythonClient pythonClient;

    private String versionId;
    private final String dataBase64 =
            Base64.getEncoder().encodeToString("fake docx bytes".getBytes(StandardCharsets.UTF_8));

    @BeforeEach
    void seed() {
        String contractId = UUID.randomUUID().toString();
        versionId = UUID.randomUUID().toString();
        db.sql("INSERT INTO contract (id, title, contract_type, status) VALUES (:id, 'c.docx', '技术服务合同', 'ACTIVE')")
                .param("id", contractId).update();
        db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version)
                VALUES (:id, :cid, 1, 'FILE', 'DOCX', :text, :sha, :count, 'docx-parser', 'v1', 'v1')
                """)
                .param("id", versionId).param("cid", contractId).param("text", FULL_TEXT)
                .param("sha", fingerprint.sha256Hex(FULL_TEXT)).param("count", FULL_TEXT.length()).update();
        insertBlock("p0001", 1, TEXT1, 1);
        insertBlock("p0002", 2, TEXT2, 2);
        when(pythonClient.exportDocx(anyString())).thenReturn(dataBase64);
    }

    private void insertBlock(String blockId, int seq, String text, int paragraphNo) {
        db.sql("""
                INSERT INTO contract_block
                    (id, contract_version_id, block_id, seq_no, block_type, text, char_count,
                     locator_type, docx_paragraph_no, locator_json)
                VALUES (:id, :vid, :blockId, :seq, 'PARAGRAPH', :text, :count, 'DOCX_BODY', :para, JSON_OBJECT())
                """)
                .param("id", UUID.randomUUID().toString()).param("vid", versionId).param("blockId", blockId)
                .param("seq", seq).param("text", text).param("count", text.length()).param("para", paragraphNo)
                .update();
    }

    @Test
    void 导出校验通过返回文件() {
        when(pythonClient.parseStrict(anyString(), anyString())).thenReturn(new ParseResult(
                "c.docx", "docx",
                List.of(new Block("p0001", TEXT1, "正文段落 1", null),
                        new Block("p0002", TEXT2, "正文段落 2", null)),
                fingerprint.sha256Hex(FULL_TEXT), List.of()));

        Map<String, Object> result = exportService.exportDocx(versionId, "tester");
        assertThat(result.get("verificationStatus")).isEqualTo("PASSED");
        assertThat(result.get("dataBase64")).isEqualTo(dataBase64);
        // 标题已含 .docx 时不得重复追加扩展名
        assertThat(result.get("fileName")).isEqualTo("c.docx");
    }

    @Test
    void 导出校验失败不返回文件() {
        when(pythonClient.parseStrict(anyString(), anyString())).thenReturn(new ParseResult(
                "c.docx", "docx",
                List.of(new Block("p0001", TEXT1, "正文段落 1", null),
                        new Block("p0002", "改过的内容。", "正文段落 2", null)),
                fingerprint.sha256Hex(TEXT1 + "\n改过的内容。"), List.of()));

        assertThatThrownBy(() -> exportService.exportDocx(versionId, "tester"))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.CONFLICT));

        // 导出记录保留且标记 FAILED（供排查）
        Integer failed = db.sql("""
                SELECT COUNT(*) FROM contract_export
                 WHERE contract_version_id = :vid AND verification_status = 'FAILED'
                """).param("vid", versionId).query(Integer.class).single();
        assertThat(failed).isEqualTo(1);
    }
}
