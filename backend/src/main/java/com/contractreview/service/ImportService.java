package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.persistence.ContractRepository;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.ParseResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 合同导入服务（T2.8）。
 *
 * <p>文件/粘贴 → 经 {@code PythonClient} 调 {@code POST /internal/parse} →
 * 同事务写 contract + contract_version + contract_version_source + contract_block；
 * 粘贴保存逐字快照。解析为纯读操作，在事务外完成（不持连接），落库走 TransactionTemplate。</p>
 */
@Service
public class ImportService {

    /** 导入结果（合同 + 首个版本指针）。 */
    public record ImportResult(String contractId, String versionId) {}

    /** 块位置映射结果。 */
    private record Locator(String locatorType, String blockType, Integer pdfPageNo,
            Integer docxParagraphNo, Integer docxTableNo, Integer docxRowNo,
            Integer pasteParagraphNo) {}

    private static final Pattern DOCX_BODY = Pattern.compile("^正文段落 (\\d+)$");
    private static final Pattern DOCX_TABLE = Pattern.compile("^表格块 (\\d+) 第 (\\d+) 行$");
    private static final Pattern PDF_PAGE = Pattern.compile("^PDF 第 (\\d+) 页第 (\\d+) 文本块$");

    private static final String NORMALIZATION_VERSION = "v1";

    private static final Logger log = LoggerFactory.getLogger(ImportService.class);

    private final ContractRepository contractRepository;
    private final RequestFingerprint fingerprint;
    private final PythonClient pythonClient;
    private final TransactionTemplate tx;

    public ImportService(ContractRepository contractRepository, RequestFingerprint fingerprint,
            PythonClient pythonClient, PlatformTransactionManager transactionManager) {
        this.contractRepository = contractRepository;
        this.fingerprint = fingerprint;
        this.pythonClient = pythonClient;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 文件导入：Python parse → 同事务落库（source_kind=FILE）。 */
    public ImportResult importFromFile(String filename, String dataBase64) {
        byte[] bytes = decode(dataBase64);
        ParseResult parsed = pythonClient.parse(filename, dataBase64);
        if (!parsed.format().equalsIgnoreCase("docx") && !parsed.format().equalsIgnoreCase("pdf")) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "仅支持 DOCX/PDF 文件导入，纯文本请改用粘贴");
        }
        ImportResult result = tx.execute(status -> persistFile(filename, bytes, parsed));
        buildContractIndex(result.versionId(),
                parsed.blocks().stream().map(PythonClient.Block::id).toList(),
                parsed.blocks().stream().map(PythonClient.Block::text).toList());
        return result;
    }

    /** 粘贴导入：逐字快照 + 按行切块（source_kind=PASTED_TEXT）。 */
    public ImportResult importFromPaste(String text) {
        if (text == null || text.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "粘贴内容不能为空");
        }
        String rawSnapshot = text; // 逐字快照（不 trim、不规范化）
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n", -1)) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                lines.add(trimmed);
            }
        }
        if (lines.isEmpty()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "粘贴内容不能为空");
        }
        String normalized = String.join("\n", lines);
        if (normalized.length() > 20000) {
            throw new ConflictException(ErrorCode.TEXT_LIMIT, "粘贴正文超过 20000 字符上限");
        }
        ImportResult result = tx.execute(status -> persistPaste(normalized, rawSnapshot));
        List<String> blockIds = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            blockIds.add(String.format("p%04d", i + 1));
        }
        buildContractIndex(result.versionId(), blockIds, lines);
        return result;
    }

    /** 合同版本索引构建（派生产物，失败不影响导入；历史检索返回空并界面标识 degraded）。 */
    private void buildContractIndex(String versionId, List<String> blockIds, List<String> texts) {
        List<Map<String, Object>> blocks = new ArrayList<>();
        for (int i = 0; i < blockIds.size(); i++) {
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("docId", versionId + ":" + blockIds.get(i));
            b.put("text", texts.get(i));
            b.put("versionId", versionId);
            b.put("blockId", blockIds.get(i));
            b.put("seqNo", i + 1);
            blocks.add(b);
        }
        try {
            pythonClient.contractBuild(versionId, blocks);
            // M2-3：索引状态显式化——构建成功方可参与历史检索
            contractRepository.markIndexStatus(versionId, "BUILT");
        } catch (Exception e) {
            // 降级设计：派生索引失败不阻断合同导入，历史检索跳过该版本并明确降级
            contractRepository.markIndexStatus(versionId, "FAILED");
            log.warn("合同版本 {} 索引构建失败（历史检索将跳过并降级）：{}", versionId, e.getMessage());
        }
    }

    private ImportResult persistFile(String filename, byte[] bytes, ParseResult parsed) {
        String contractId = UUID.randomUUID().toString();
        String versionId = UUID.randomUUID().toString();
        String format = parsed.format().toUpperCase();
        String sourceKind = "FILE";
        String parserName = parsed.format().equalsIgnoreCase("pdf") ? "pypdf" : "python-docx";
        String mime = parsed.format().equalsIgnoreCase("pdf")
                ? "application/pdf"
                : "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

        contractRepository.insertContract(contractId, parsed.name(), "技术服务合同");
        int versionNo = contractRepository.nextVersionNo(contractId);
        String extractedText = String.join("\n",
                parsed.blocks().stream().map(PythonClient.Block::text).toList());
        contractRepository.insertVersion(versionId, contractId, versionNo, sourceKind, format,
                extractedText, parsed.sha256(), extractedText.length(),
                parserName, "v1", NORMALIZATION_VERSION,
                pageCountOf(parsed), null);
        contractRepository.insertSource(versionId, sourceKind, parsed.name(), mime,
                (long) bytes.length, fingerprint.sha256Hex(bytes), bytes, null, null);
        persistBlocks(versionId, parsed.blocks(), sourceKind);
        contractRepository.updateCurrentVersion(contractId, versionId);
        return new ImportResult(contractId, versionId);
    }

    private ImportResult persistPaste(String normalized, String rawSnapshot) {
        String contractId = UUID.randomUUID().toString();
        String versionId = UUID.randomUUID().toString();
        String sourceKind = "PASTED_TEXT";

        contractRepository.insertContract(contractId, "粘贴文本", "技术服务合同");
        int versionNo = contractRepository.nextVersionNo(contractId);
        contractRepository.insertVersion(versionId, contractId, versionNo, sourceKind, "TEXT",
                normalized, fingerprint.sha256Hex(normalized), normalized.length(),
                "paste-text", "v1", NORMALIZATION_VERSION, null, null);
        contractRepository.insertSource(versionId, sourceKind, null, null, null, null, null,
                rawSnapshot, fingerprint.sha256Hex(rawSnapshot));

        int seq = 1;
        for (String line : normalized.split("\n", -1)) {
            contractRepository.insertBlock(UUID.randomUUID().toString(), versionId,
                    String.format("p%04d", seq), seq, "PARAGRAPH", line, line.length(),
                    "PASTED_TEXT", null, null, null, null, seq, "{}");
            seq++;
        }
        contractRepository.updateCurrentVersion(contractId, versionId);
        return new ImportResult(contractId, versionId);
    }

    private void persistBlocks(String versionId, List<PythonClient.Block> blocks, String sourceKind) {
        int seq = 1;
        for (PythonClient.Block b : blocks) {
            Locator loc = sourceKind.equals("PASTED_TEXT")
                    ? new Locator("PASTED_TEXT", "PARAGRAPH", null, null, null, null, seq)
                    : parseLocator(b.source());
            contractRepository.insertBlock(UUID.randomUUID().toString(), versionId, b.id(), seq,
                    loc.blockType(), b.text(), b.text().length(), loc.locatorType(), loc.pdfPageNo(),
                    loc.docxParagraphNo(), loc.docxTableNo(), loc.docxRowNo(), loc.pasteParagraphNo(),
                    "{}");
            seq++;
        }
    }

    private Locator parseLocator(String source) {
        Matcher body = DOCX_BODY.matcher(source);
        if (body.matches()) {
            return new Locator("DOCX_BODY", "PARAGRAPH", null, Integer.parseInt(body.group(1)),
                    null, null, null);
        }
        Matcher table = DOCX_TABLE.matcher(source);
        if (table.matches()) {
            return new Locator("DOCX_TABLE", "TABLE_CELL", null, null,
                    Integer.parseInt(table.group(1)), Integer.parseInt(table.group(2)), null);
        }
        Matcher pdf = PDF_PAGE.matcher(source);
        if (pdf.matches()) {
            return new Locator("PDF_PAGE", "PARAGRAPH", Integer.parseInt(pdf.group(1)), null,
                    null, null, null);
        }
        return new Locator("OTHER", "PARAGRAPH", null, null, null, null, null);
    }

    private Integer pageCountOf(ParseResult parsed) {
        if (!parsed.format().equalsIgnoreCase("pdf")) {
            return null;
        }
        return parsed.blocks().stream()
                .map(PythonClient.Block::page)
                .filter(java.util.Objects::nonNull)
                .max(Integer::compareTo)
                .orElse(null);
    }

    private byte[] decode(String dataBase64) {
        try {
            return Base64.getDecoder().decode(dataBase64);
        } catch (IllegalArgumentException e) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "文件内容不是合法的 Base64 编码");
        }
    }
}
