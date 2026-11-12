package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.Json;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.persistence.ContractRepository;
import com.contractreview.persistence.ContractRepository.ContractBlock;
import com.contractreview.persistence.ContractRepository.ContractVersionDetail;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.ParseResult;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 导出服务（T4.3 导出闭环）。
 *
 * <p>经 {@code PythonClient} 调 {@code POST /internal/export-docx} 生成 DOCX，写
 * {@code contract_export}(expected_sha=版本摘要)；随后用 {@code /internal/parse}
 * {@code normalize:"strict"} 模式重新解析，逐块比对 + SHA-256 一致才标记 PASSED，
 * 不一致标记 FAILED 并保留两端摘要。</p>
 */
@Service
public class ExportService {

    private final ContractRepository contractRepository;
    private final PythonClient pythonClient;
    private final RequestFingerprint fingerprint;
    private final JsonMapper mapper = Json.MAPPER;

    public ExportService(ContractRepository contractRepository, PythonClient pythonClient,
            RequestFingerprint fingerprint) {
        this.contractRepository = contractRepository;
        this.pythonClient = pythonClient;
        this.fingerprint = fingerprint;
    }

    /** 导出 DOCX 并回读校验（严格规范化逐块比对）。 */
    public Map<String, Object> exportDocx(String versionId, String exportedBy) {
        // 先做廉价校验，避免为非法入参付出一次 Python 导出调用
        if (exportedBy != null && exportedBy.length() > 100) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "exportedBy 超过 100 字符上限");
        }
        ContractVersionDetail version = contractRepository.findVersionDetailById(versionId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "版本不存在：" + versionId));
        List<ContractBlock> blocks = contractRepository.findBlocksByVersion(versionId);
        String text = blocks.stream().map(ContractBlock::text).collect(Collectors.joining("\n"));

        // 生成 DOCX（正文逐段写入）
        String dataBase64 = pythonClient.exportDocx(text);
        byte[] docxBytes;
        try {
            docxBytes = Base64.getDecoder().decode(dataBase64);
        } catch (IllegalArgumentException e) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "导出服务返回的 DOCX 不是合法 Base64");
        }
        String fileSha256 = fingerprint.sha256Hex(docxBytes);
        String title = contractRepository.findContractTitle(version.contractId()).orElse("contract");
        // 文件导入的合同标题通常已含 .docx，避免导出为 xxx.docx.docx
        String baseName = title.replaceFirst("(?i)\\.docx$", "").trim();
        String fileName = (baseName.isEmpty() ? "contract" : baseName) + ".docx";

        // 写导出记录（PENDING，expected = 版本摘要）
        String exportId = UUID.randomUUID().toString();
        String by = exportedBy == null || exportedBy.isBlank() ? "system" : exportedBy;
        contractRepository.insertExport(exportId, versionId, fileName, fileSha256, docxBytes.length,
                by, version.textSha256());

        // 严格规范化回读解析 + 逐块比对
        ParseResult reparsed = pythonClient.parseStrict(fileName, dataBase64);
        boolean blocksMatch = matchBlocks(blocks, reparsed.blocks());
        boolean passed = version.textSha256().equals(reparsed.sha256()) && blocksMatch;
        String status = passed ? "PASSED" : "FAILED";
        contractRepository.updateExportVerification(exportId, reparsed.sha256(), status,
                details(passed, blocksMatch, version.textSha256(), reparsed.sha256()));

        // M1-6：FAILED 不交付文件——保留导出记录与两端摘要，返回 409 供排查（AC-EXP-002）
        if (!passed) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "导出校验失败（导出记录已保留）：exportId=" + exportId
                    + "，expectedTextSha256=" + version.textSha256()
                    + "，verifiedTextSha256=" + reparsed.sha256()
                    + "，blocksMatch=" + blocksMatch);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exportId", exportId);
        result.put("versionId", versionId);
        result.put("fileName", fileName);
        result.put("fileSha256", fileSha256);
        result.put("fileSizeBytes", docxBytes.length);
        result.put("verificationStatus", status);
        result.put("expectedTextSha256", version.textSha256());
        result.put("verifiedTextSha256", reparsed.sha256());
        result.put("dataBase64", dataBase64);
        return result;
    }

    private boolean matchBlocks(List<ContractBlock> expected, List<PythonClient.Block> actual) {
        if (expected.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!expected.get(i).text().equals(actual.get(i).text())) {
                return false;
            }
        }
        return true;
    }

    private String details(boolean passed, boolean blocksMatch, String expectedSha, String verifiedSha) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("passed", passed);
        d.put("blocksMatch", blocksMatch);
        d.put("expectedTextSha256", expectedSha);
        d.put("verifiedTextSha256", verifiedSha);
        try {
            return mapper.writeValueAsString(d);
        } catch (JacksonException e) {
            return "{}";
        }
    }
}
