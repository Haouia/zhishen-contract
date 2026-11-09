package com.contractreview.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 合同聚合 Repository（JdbcClient 手写 SQL，不用 JPA）。
 *
 * <p>负责表：{@code contract}、{@code contract_version}、{@code contract_version_source}、
 * {@code contract_block}、{@code contract_version_confirmation}、{@code contract_export}。</p>
 *
 * <p>不变量（§7.1）：合同版本按「只追加」使用；确认记录由触发器禁止更新；
 * 块 char_count 用 CHAR_LENGTH 且由 CHECK 强制；current_version_id 指针由服务层事务维护。</p>
 */
@Repository
public class ContractRepository {

    /** 合同版本头（网关 context/绑定校验所需）。 */
    public record ContractVersion(String id, String contractId, int versionNo,
            String sourceKind, String sourceFormat, String textSha256, String extractionWarnings) {}

    /** 合同块（read/search 工具与 context 的 document.blocks 数据源）。 */
    public record ContractBlock(String blockId, int seqNo, String text, String locatorType,
            Integer pdfPageNo, Integer docxParagraphNo, Integer docxTableNo,
            Integer docxRowNo, Integer pasteParagraphNo) {

        /** 人类可读来源描述（与 context-response 样例 {@code source} 对齐）。 */
        public String source() {
            return switch (locatorType) {
                case "DOCX_BODY" -> "正文段落 " + docxParagraphNo;
                case "DOCX_TABLE" -> "表格 " + docxTableNo + " 行 " + docxRowNo;
                case "PASTED_TEXT" -> "粘贴段落 " + pasteParagraphNo;
                case "PDF_PAGE" -> "第 " + pdfPageNo + " 页";
                default -> locatorType;
            };
        }

        /** 页码（仅 PDF 有页号，非 PDF 为 null）。 */
        public Integer page() {
            return "PDF_PAGE".equals(locatorType) ? pdfPageNo : null;
        }
    }

    private final JdbcClient db;

    public ContractRepository(JdbcClient db) {
        this.db = db;
    }

    /** 按 id 查合同版本头。 */
    public Optional<ContractVersion> findVersionById(String versionId) {
        return db.sql("""
                SELECT id, contract_id, version_no, source_kind, source_format, text_sha256,
                       extraction_warnings
                  FROM contract_version
                 WHERE id = :versionId
                """)
                .param("versionId", versionId)
                .query((rs, i) -> new ContractVersion(
                        rs.getString("id"),
                        rs.getString("contract_id"),
                        rs.getInt("version_no"),
                        rs.getString("source_kind"),
                        rs.getString("source_format"),
                        rs.getString("text_sha256"),
                        rs.getString("extraction_warnings")))
                .optional();
    }

    /** 按合同 id 查标题（document.name 数据源）。 */
    public Optional<String> findContractTitle(String contractId) {
        return db.sql("SELECT title FROM contract WHERE id = :contractId")
                .param("contractId", contractId)
                .query(String.class)
                .optional();
    }

    /** 按版本 + 块 ID 查块（保持 seq_no 顺序）。空列表直接返回，避免生成非法 {@code IN ()}。 */
    public List<ContractBlock> findBlocksByIds(String versionId, List<String> blockIds) {
        if (blockIds == null || blockIds.isEmpty()) {
            return List.of();
        }
        return db.sql("""
                SELECT block_id, seq_no, text, locator_type, pdf_page_no, docx_paragraph_no,
                       docx_table_no, docx_row_no, paste_paragraph_no
                  FROM contract_block
                 WHERE contract_version_id = :versionId AND block_id IN (:blockIds)
                 ORDER BY seq_no
                """)
                .param("versionId", versionId)
                .param("blockIds", blockIds)
                .query(BLOCK_MAPPER)
                .list();
    }

    /** 按版本全量块（document.blocks 数据源）。 */
    public List<ContractBlock> findBlocksByVersion(String versionId) {
        return db.sql("""
                SELECT block_id, seq_no, text, locator_type, pdf_page_no, docx_paragraph_no,
                       docx_table_no, docx_row_no, paste_paragraph_no
                  FROM contract_block
                 WHERE contract_version_id = :versionId
                 ORDER BY seq_no
                """)
                .param("versionId", versionId)
                .query(BLOCK_MAPPER)
                .list();
    }

    /**
     * 当前版本字面关键词匹配（search_contract 工具；上限由调用方控制）。
     *
     * <p>用户输入按字面匹配：{@code \ % _} 先转义，SQL 声明 {@code ESCAPE '\\'}，
     * 否则输入 {@code %} 会退化为全表匹配。</p>
     */
    public List<ContractBlock> searchBlocks(String versionId, String query, int limit) {
        return db.sql("""
                SELECT block_id, seq_no, text, locator_type, pdf_page_no, docx_paragraph_no,
                       docx_table_no, docx_row_no, paste_paragraph_no
                  FROM contract_block
                 WHERE contract_version_id = :versionId
                   AND text LIKE :pattern ESCAPE '\\\\'
                 ORDER BY seq_no
                 LIMIT :limit
                """)
                .param("versionId", versionId)
                .param("pattern", "%" + escapeLike(query) + "%")
                .param("limit", limit)
                .query(BLOCK_MAPPER)
                .list();
    }

    /** LIKE 特殊字符转义（反斜杠优先）。 */
    private static String escapeLike(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static final org.springframework.jdbc.core.RowMapper<ContractBlock> BLOCK_MAPPER =
            (rs, i) -> new ContractBlock(
                    rs.getString("block_id"),
                    rs.getInt("seq_no"),
                    rs.getString("text"),
                    rs.getString("locator_type"),
                    nullableInt(rs.getObject("pdf_page_no")),
                    nullableInt(rs.getObject("docx_paragraph_no")),
                    nullableInt(rs.getObject("docx_table_no")),
                    nullableInt(rs.getObject("docx_row_no")),
                    nullableInt(rs.getObject("paste_paragraph_no")));

    private static Integer nullableInt(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    /** 合同头（列表/详情查询）。 */
    public record ContractHeader(String id, String title, String contractType,
            String description, String status, String currentVersionId, LocalDateTime createdAt) {}

    /** 合同版本摘要（版本列表）。 */
    public record ContractVersionDetail(String id, String contractId, int versionNo,
            String parentVersionId, String sourceKind, String sourceFormat, String textSha256,
            int textCharCount, String parserName, String parserVersion, String normalizationVersion,
            Integer pageCount, String extractionWarnings, LocalDateTime createdAt) {}

    /** 版本确认记录（CONTENT/PARTY，追加写、触发器禁止更新）。 */
    public record Confirmation(String id, String contractVersionId, String confirmationType,
            String partyName, String partyRole, String partyRoleNote, String confirmedBy,
            LocalDateTime confirmedAt, String note) {}

    // ── 导入（同事务由 ImportService 编排） ─────────────────────────────

    /** 插入合同逻辑对象。 */
    public int insertContract(String id, String title, String contractType) {
        return db.sql("""
                INSERT INTO contract (id, title, contract_type, status)
                VALUES (:id, :title, :contractType, 'ACTIVE')
                """)
                .param("id", id)
                .param("title", title)
                .param("contractType", contractType)
                .update();
    }

    /** 取合同下一个版本号（1 起）。 */
    public int nextVersionNo(String contractId) {
        Integer max = db.sql("""
                SELECT COALESCE(MAX(version_no), 0) FROM contract_version WHERE contract_id = :contractId
                """)
                .param("contractId", contractId)
                .query(Integer.class)
                .single();
        return max + 1;
    }

    /** 插入合同版本（extracted_text 为规范化正文，text_sha256 为规范化摘要）。 */
    public int insertVersion(String id, String contractId, int versionNo, String sourceKind,
            String sourceFormat, String extractedText, String textSha256, int textCharCount,
            String parserName, String parserVersion, String normalizationVersion,
            Integer pageCount, String extractionWarningsJson) {
        return db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, source_kind, source_format, extracted_text,
                     text_sha256, text_char_count, parser_name, parser_version, normalization_version,
                     page_count, extraction_warnings)
                VALUES (:id, :contractId, :versionNo, :sourceKind, :sourceFormat, :extractedText,
                     :textSha256, :textCharCount, :parserName, :parserVersion, :normalizationVersion,
                     :pageCount, :extractionWarnings)
                """)
                .param("id", id)
                .param("contractId", contractId)
                .param("versionNo", versionNo)
                .param("sourceKind", sourceKind)
                .param("sourceFormat", sourceFormat)
                .param("extractedText", extractedText)
                .param("textSha256", textSha256)
                .param("textCharCount", textCharCount)
                .param("parserName", parserName)
                .param("parserVersion", parserVersion)
                .param("normalizationVersion", normalizationVersion)
                .param("pageCount", pageCount, Types.INTEGER)
                .param("extractionWarnings", extractionWarningsJson, Types.VARCHAR)
                .update();
    }

    /** 插入修改确认生成的直接子版本（parent_version_id 指向被修改版本）。 */
    public int insertChildVersion(String id, String contractId, int versionNo, String parentVersionId,
            String sourceKind, String sourceFormat, String extractedText, String textSha256,
            int textCharCount, String parserName, String parserVersion, String normalizationVersion,
            Integer pageCount, String extractionWarningsJson, String createdByRunId,
            String createdByDecisionId) {
        return db.sql("""
                INSERT INTO contract_version
                    (id, contract_id, version_no, parent_version_id, source_kind, source_format,
                     extracted_text, text_sha256, text_char_count, parser_name, parser_version,
                     normalization_version, page_count, extraction_warnings, created_by_run_id,
                     created_by_decision_id)
                VALUES (:id, :contractId, :versionNo, :parentVersionId, :sourceKind, :sourceFormat,
                     :extractedText, :textSha256, :textCharCount, :parserName, :parserVersion,
                     :normalizationVersion, :pageCount, :extractionWarnings, :createdByRunId,
                     :createdByDecisionId)
                """)
                .param("id", id)
                .param("contractId", contractId)
                .param("versionNo", versionNo)
                .param("parentVersionId", parentVersionId)
                .param("sourceKind", sourceKind)
                .param("sourceFormat", sourceFormat)
                .param("extractedText", extractedText)
                .param("textSha256", textSha256)
                .param("textCharCount", textCharCount)
                .param("parserName", parserName)
                .param("parserVersion", parserVersion)
                .param("normalizationVersion", normalizationVersion)
                .param("pageCount", pageCount, Types.INTEGER)
                .param("extractionWarnings", extractionWarningsJson, Types.VARCHAR)
                .param("createdByRunId", createdByRunId, Types.VARCHAR)
                .param("createdByDecisionId", createdByDecisionId, Types.VARCHAR)
                .update();
    }

    /** 查某版本某锚点块的原文（候选复核与块序应用数据源）。 */
    public Optional<String> findBlockText(String versionId, String blockId) {
        return db.sql("""
                SELECT text FROM contract_block
                 WHERE contract_version_id = :versionId AND block_id = :blockId
                """)
                .param("versionId", versionId)
                .param("blockId", blockId)
                .query(String.class)
                .optional();
    }

    /** 插入版本原始输入（文件原文件或粘贴逐字快照；两分支由 CHECK 约束强制）。 */
    public int insertSource(String versionId, String sourceKind, String originalFilename,
            String originalMime, Long originalSizeBytes, String originalSha256, byte[] originalContent,
            String rawTextSnapshot, String rawTextSha256) {
        return db.sql("""
                INSERT INTO contract_version_source
                    (contract_version_id, source_kind, original_filename, original_mime,
                     original_size_bytes, original_sha256, original_content, raw_text_snapshot, raw_text_sha256)
                VALUES (:versionId, :sourceKind, :originalFilename, :originalMime,
                     :originalSizeBytes, :originalSha256, :originalContent, :rawTextSnapshot, :rawTextSha256)
                """)
                .param("versionId", versionId)
                .param("sourceKind", sourceKind)
                .param("originalFilename", originalFilename, Types.VARCHAR)
                .param("originalMime", originalMime, Types.VARCHAR)
                .param("originalSizeBytes", originalSizeBytes, Types.BIGINT)
                .param("originalSha256", originalSha256, Types.VARCHAR)
                .param("originalContent", originalContent, Types.BLOB)
                .param("rawTextSnapshot", rawTextSnapshot, Types.VARCHAR)
                .param("rawTextSha256", rawTextSha256, Types.VARCHAR)
                .update();
    }

    /** 插入文档块（seq_no 1 起；locator_json 记录位置；char_count 由 DB CHECK 兜底）。 */
    public int insertBlock(String id, String versionId, String blockId, int seqNo, String blockType,
            String text, int charCount, String locatorType, Integer pdfPageNo, Integer docxParagraphNo,
            Integer docxTableNo, Integer docxRowNo, Integer pasteParagraphNo, String locatorJson) {
        return db.sql("""
                INSERT INTO contract_block
                    (id, contract_version_id, block_id, seq_no, block_type, text, char_count,
                     locator_type, pdf_page_no, docx_paragraph_no, docx_table_no, docx_row_no,
                     paste_paragraph_no, locator_json)
                VALUES (:id, :versionId, :blockId, :seqNo, :blockType, :text, :charCount,
                     :locatorType, :pdfPageNo, :docxParagraphNo, :docxTableNo, :docxRowNo,
                     :pasteParagraphNo, :locatorJson)
                """)
                .param("id", id)
                .param("versionId", versionId)
                .param("blockId", blockId)
                .param("seqNo", seqNo)
                .param("blockType", blockType)
                .param("text", text)
                .param("charCount", charCount)
                .param("locatorType", locatorType)
                .param("pdfPageNo", pdfPageNo, Types.INTEGER)
                .param("docxParagraphNo", docxParagraphNo, Types.INTEGER)
                .param("docxTableNo", docxTableNo, Types.INTEGER)
                .param("docxRowNo", docxRowNo, Types.INTEGER)
                .param("pasteParagraphNo", pasteParagraphNo, Types.INTEGER)
                .param("locatorJson", locatorJson)
                .update();
    }

    /** 回填合同当前版本指针（导入完成后）。 */
    public int updateCurrentVersion(String contractId, String versionId) {
        return db.sql("UPDATE contract SET current_version_id = :versionId WHERE id = :contractId")
                .param("versionId", versionId)
                .param("contractId", contractId)
                .update();
    }

    /** 回填子版本的创建决定（两段式：先建子版本再落决定，最后回填 created_by_decision_id）。 */
    public int backfillChildVersionDecision(String versionId, String decisionId) {
        return db.sql("""
                UPDATE contract_version SET created_by_decision_id = :decisionId WHERE id = :id
                """)
                .param("decisionId", decisionId)
                .param("id", versionId)
                .update();
    }

    /** 更新合同版本派生索引状态（NOT_BUILT / BUILT / FAILED，M2-3）。 */
    public int markIndexStatus(String versionId, String status) {
        return db.sql("UPDATE contract_version SET index_status = :status WHERE id = :id")
                .param("status", status)
                .param("id", versionId)
                .update();
    }

    /** 查询合同版本派生索引状态（缺省 NOT_BUILT）。 */
    public Optional<String> findIndexStatus(String versionId) {
        return db.sql("SELECT index_status FROM contract_version WHERE id = :id")
                .param("id", versionId)
                .query(String.class)
                .optional();
    }

    /** 版本是否为所属合同的当前版本（contract.current_version_id = version.id，M3-2）。 */
    public boolean isCurrentVersion(String versionId) {
        Integer count = db.sql("""
                SELECT COUNT(*) FROM contract_version cv
                  JOIN contract c ON c.id = cv.contract_id
                 WHERE cv.id = :versionId AND c.current_version_id = cv.id
                """)
                .param("versionId", versionId)
                .query(Integer.class)
                .single();
        return count != null && count > 0;
    }

    // ── 导出（contract_export，T4.3） ─────────────────────────────

    /** 导出校验结果（回读）。 */
    public record Export(String id, String contractVersionId, String fileName, String fileSha256,
            long fileSizeBytes, String exportedBy, String expectedTextSha256,
            String verifiedTextSha256, String verificationStatus, String verificationDetails,
            LocalDateTime verifiedAt) {}

    /** 插入导出记录（PENDING，expected_text_sha256 为待校验的版本摘要）。 */
    public int insertExport(String id, String versionId, String fileName, String fileSha256,
            long fileSizeBytes, String exportedBy, String expectedTextSha256) {
        return db.sql("""
                INSERT INTO contract_export
                    (id, contract_version_id, file_name, file_sha256, file_size_bytes,
                     exported_by, expected_text_sha256, verification_status)
                VALUES (:id, :versionId, :fileName, :fileSha256, :fileSizeBytes,
                     :exportedBy, :expectedTextSha256, 'PENDING')
                """)
                .param("id", id)
                .param("versionId", versionId)
                .param("fileName", fileName)
                .param("fileSha256", fileSha256)
                .param("fileSizeBytes", fileSizeBytes)
                .param("exportedBy", exportedBy)
                .param("expectedTextSha256", expectedTextSha256)
                .update();
    }

    /** 更新导出校验结果（PENDING → PASSED/FAILED）。 */
    public int updateExportVerification(String id, String verifiedTextSha256, String status,
            String detailsJson) {
        return db.sql("""
                UPDATE contract_export
                   SET verified_text_sha256 = :verifiedTextSha256,
                       verification_status = :status,
                       verification_details = :details,
                       verified_at = CURRENT_TIMESTAMP(3)
                 WHERE id = :id AND verification_status = 'PENDING'
                """)
                .param("id", id)
                .param("verifiedTextSha256", verifiedTextSha256, Types.VARCHAR)
                .param("status", status)
                .param("details", detailsJson, Types.VARCHAR)
                .update();
    }

    // ── 查询 ────────────────────────────────────────────────────────

    /** 按合同 id 查合同头。 */
    public Optional<ContractHeader> findContractById(String contractId) {
        return db.sql("""
                SELECT id, title, contract_type, description, status, current_version_id, created_at
                  FROM contract
                 WHERE id = :contractId
                """)
                .param("contractId", contractId)
                .query((rs, i) -> new ContractHeader(
                        rs.getString("id"),
                        rs.getString("title"),
                        rs.getString("contract_type"),
                        rs.getString("description"),
                        rs.getString("status"),
                        rs.getString("current_version_id"),
                        rs.getObject("created_at", LocalDateTime.class)))
                .optional();
    }

    /** 按合同 id 查全部版本（新→旧）。 */
    public List<ContractVersionDetail> findVersionsByContract(String contractId) {
        return db.sql("""
                SELECT id, contract_id, version_no, parent_version_id, source_kind, source_format,
                       text_sha256, text_char_count, parser_name, parser_version, normalization_version,
                       page_count, extraction_warnings, created_at
                  FROM contract_version
                 WHERE contract_id = :contractId
                 ORDER BY version_no DESC
                """)
                .param("contractId", contractId)
                .query(VERSION_DETAIL_MAPPER)
                .list();
    }

    /** 按版本 id 查版本详情。 */
    public Optional<ContractVersionDetail> findVersionDetailById(String versionId) {
        return db.sql("""
                SELECT id, contract_id, version_no, parent_version_id, source_kind, source_format,
                       text_sha256, text_char_count, parser_name, parser_version, normalization_version,
                       page_count, extraction_warnings, created_at
                  FROM contract_version
                 WHERE id = :versionId
                """)
                .param("versionId", versionId)
                .query(VERSION_DETAIL_MAPPER)
                .optional();
    }

    // ── 确认（CONTENT/PARTY，追加写、幂等、不预选角色） ──────────────

    /** 查某版本某类型的确认（幂等复用）。 */
    public Optional<Confirmation> findConfirmation(String versionId, String type) {
        return db.sql("""
                SELECT id, contract_version_id, confirmation_type, party_name, party_role,
                       party_role_note, confirmed_by, confirmed_at, note
                  FROM contract_version_confirmation
                 WHERE contract_version_id = :versionId AND confirmation_type = :type
                """)
                .param("versionId", versionId)
                .param("type", type)
                .query(CONFIRMATION_MAPPER)
                .optional();
    }

    /** 插入确认（调用方须先 findConfirmation 保证幂等；uk_cvc_version_type 兜底）。 */
    public int insertConfirmation(String id, String versionId, String type, String partyName,
            String partyRole, String partyRoleNote, String confirmedBy, String note) {
        return db.sql("""
                INSERT INTO contract_version_confirmation
                    (id, contract_version_id, confirmation_type, party_name, party_role,
                     party_role_note, confirmed_by, note)
                VALUES (:id, :versionId, :type, :partyName, :partyRole,
                     :partyRoleNote, :confirmedBy, :note)
                """)
                .param("id", id)
                .param("versionId", versionId)
                .param("type", type)
                .param("partyName", partyName, Types.VARCHAR)
                .param("partyRole", partyRole, Types.VARCHAR)
                .param("partyRoleNote", partyRoleNote, Types.VARCHAR)
                .param("confirmedBy", confirmedBy)
                .param("note", note, Types.VARCHAR)
                .update();
    }

    /** 查某版本全部确认记录。 */
    public List<Confirmation> listConfirmations(String versionId) {
        return db.sql("""
                SELECT id, contract_version_id, confirmation_type, party_name, party_role,
                       party_role_note, confirmed_by, confirmed_at, note
                  FROM contract_version_confirmation
                 WHERE contract_version_id = :versionId
                 ORDER BY confirmation_type, confirmed_at
                """)
                .param("versionId", versionId)
                .query(CONFIRMATION_MAPPER)
                .list();
    }

    private static final org.springframework.jdbc.core.RowMapper<ContractVersionDetail> VERSION_DETAIL_MAPPER =
            (rs, i) -> new ContractVersionDetail(
                    rs.getString("id"),
                    rs.getString("contract_id"),
                    rs.getInt("version_no"),
                    rs.getString("parent_version_id"),
                    rs.getString("source_kind"),
                    rs.getString("source_format"),
                    rs.getString("text_sha256"),
                    rs.getInt("text_char_count"),
                    rs.getString("parser_name"),
                    rs.getString("parser_version"),
                    rs.getString("normalization_version"),
                    nullableInt(rs.getObject("page_count")),
                    rs.getString("extraction_warnings"),
                    rs.getObject("created_at", LocalDateTime.class));

    private static final org.springframework.jdbc.core.RowMapper<Confirmation> CONFIRMATION_MAPPER =
            (rs, i) -> new Confirmation(
                    rs.getString("id"),
                    rs.getString("contract_version_id"),
                    rs.getString("confirmation_type"),
                    rs.getString("party_name"),
                    rs.getString("party_role"),
                    rs.getString("party_role_note"),
                    rs.getString("confirmed_by"),
                    rs.getObject("confirmed_at", LocalDateTime.class),
                    rs.getString("note"));
}
