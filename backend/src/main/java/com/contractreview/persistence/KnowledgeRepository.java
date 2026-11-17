package com.contractreview.persistence;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 知识聚合 Repository（JdbcClient 手写 SQL）。
 *
 * <p>负责表：{@code knowledge_source}、{@code knowledge_snapshot}、{@code knowledge_chunk}、
 * {@code knowledge_base_version}、{@code knowledge_base_version_item}、
 * {@code official_source_registry}、{@code official_source_check}、
 * {@code knowledge_snapshot_review}、{@code legal_reference}。</p>
 *
 * <p>不变量（§7.1）：已发布快照禁止原地修改/删除（触发器）；知识库版本成员必须是 PUBLISHED
 * 快照且摘要一致；全库最多一个 ACTIVE 知识库版本。</p>
 */
@Repository
public class KnowledgeRepository {

    /** 知识来源。 */
    public record KnowledgeSource(String id, String sourceCode, String title, String sourceType,
            String issuingAuthority, String jurisdiction, String sourceOrigin) {}

    /** 知识快照。 */
    public record KnowledgeSnapshot(String id, String sourceId, int revisionNo, String versionLabel,
            String title, String content, String contentSha256, String obtainedVia,
            String publishStatus, String legalEffectStatus, String legalEffectSource,
            String sourceUrl, LocalDateTime fetchedAt, LocalDateTime verifiedAt, String verifiedBy,
            LocalDateTime publishedAt, String publishedKbVersionId, LocalDateTime rejectedAt,
            String rejectedBy, String rejectionReason, String supersedesSnapshotId) {}

    /** 知识切分块。 */
    public record KnowledgeChunk(long id, String snapshotId, String chunkId, String articleNo,
            int seqNo, String chunkType, String text, int charStart, int charEnd, Integer tokenCount) {}

    /** 知识库版本。 */
    public record KnowledgeBaseVersion(String id, String versionLabel, String status,
            String embeddingModel, String embeddingModelVersion, String chunkConfig,
            String retrievalConfig, String chromaCollection, Integer snapshotCount, Integer chunkCount,
            boolean indexDegraded) {}

    /** 知识库版本成员快照。 */
    public record VersionItem(String kbVersionId, String snapshotId, String snapshotContentSha256) {}

    private static final RowMapper<KnowledgeSource> SOURCE_MAPPER = (rs, i) -> new KnowledgeSource(
            rs.getString("id"), rs.getString("source_code"), rs.getString("title"),
            rs.getString("source_type"), rs.getString("issuing_authority"),
            rs.getString("jurisdiction"), rs.getString("source_origin"));

    private static final RowMapper<KnowledgeSnapshot> SNAPSHOT_MAPPER = (rs, i) -> new KnowledgeSnapshot(
            rs.getString("id"), rs.getString("source_id"), rs.getInt("revision_no"),
            rs.getString("version_label"), rs.getString("title"), rs.getString("content"),
            rs.getString("content_sha256"), rs.getString("obtained_via"),
            rs.getString("publish_status"), rs.getString("legal_effect_status"),
            rs.getString("legal_effect_source"), rs.getString("source_url"),
            nullableDateTime(rs.getTimestamp("fetched_at")),
            nullableDateTime(rs.getTimestamp("verified_at")),
            rs.getString("verified_by"),
            nullableDateTime(rs.getTimestamp("published_at")),
            rs.getString("published_kb_version_id"),
            nullableDateTime(rs.getTimestamp("rejected_at")),
            rs.getString("rejected_by"), rs.getString("rejection_reason"),
            rs.getString("supersedes_snapshot_id"));

    private static final RowMapper<KnowledgeChunk> CHUNK_MAPPER = (rs, i) -> new KnowledgeChunk(
            rs.getLong("id"), rs.getString("snapshot_id"), rs.getString("chunk_id"),
            rs.getString("article_no"), rs.getInt("seq_no"), rs.getString("chunk_type"),
            rs.getString("text"), rs.getInt("char_start"), rs.getInt("char_end"),
            nullableInt(rs.getObject("token_count")));

    private final JdbcClient db;

    public KnowledgeRepository(JdbcClient db) {
        this.db = db;
    }

    // ── 知识来源 ─────────────────────────────────────────────────

    public int insertSource(String id, String sourceCode, String title, String sourceType,
            String issuingAuthority, String jurisdiction, String sourceOrigin) {
        return db.sql("""
                INSERT INTO knowledge_source
                    (id, source_code, title, source_type, issuing_authority, jurisdiction, source_origin)
                VALUES (:id, :sourceCode, :title, :sourceType, :issuingAuthority, :jurisdiction, :sourceOrigin)
                """)
                .param("id", id)
                .param("sourceCode", sourceCode)
                .param("title", title)
                .param("sourceType", sourceType)
                .param("issuingAuthority", issuingAuthority, Types.VARCHAR)
                .param("jurisdiction", jurisdiction)
                .param("sourceOrigin", sourceOrigin)
                .update();
    }

    public Optional<KnowledgeSource> findSourceById(String id) {
        return db.sql("""
                SELECT id, source_code, title, source_type, issuing_authority, jurisdiction, source_origin
                  FROM knowledge_source WHERE id = :id
                """)
                .param("id", id)
                .query((rs, i) -> new KnowledgeSource(
                        rs.getString("id"), rs.getString("source_code"), rs.getString("title"),
                        rs.getString("source_type"), rs.getString("issuing_authority"),
                        rs.getString("jurisdiction"), rs.getString("source_origin")))
                .optional();
    }

    public Optional<KnowledgeSource> findSourceByCode(String sourceCode) {
        return db.sql("""
                SELECT id, source_code, title, source_type, issuing_authority, jurisdiction, source_origin
                  FROM knowledge_source WHERE source_code = :sourceCode
                """)
                .param("sourceCode", sourceCode)
                .query((rs, i) -> new KnowledgeSource(
                        rs.getString("id"), rs.getString("source_code"), rs.getString("title"),
                        rs.getString("source_type"), rs.getString("issuing_authority"),
                        rs.getString("jurisdiction"), rs.getString("source_origin")))
                .optional();
    }

    /** 来源列表（按创建时间倒序，上限 limit）。 */
    public List<KnowledgeSource> findSources(int limit) {
        return db.sql("""
                SELECT id, source_code, title, source_type, issuing_authority, jurisdiction, source_origin
                  FROM knowledge_source ORDER BY created_at DESC, id DESC LIMIT :limit
                """)
                .param("limit", limit)
                .query(SOURCE_MAPPER)
                .list();
    }

    // ── 知识快照 ─────────────────────────────────────────────────

    public int nextRevisionNo(String sourceId) {
        Integer max = db.sql("""
                SELECT COALESCE(MAX(revision_no), 0) FROM knowledge_snapshot WHERE source_id = :sourceId
                """)
                .param("sourceId", sourceId)
                .query(Integer.class)
                .single();
        return max + 1;
    }

    /** 插入快照（PENDING_VERIFICATION 起步）。 */
    public int insertSnapshot(String id, String sourceId, int revisionNo, String versionLabel,
            String title, String content, String contentSha256, String obtainedVia,
            String legalEffectStatus, String legalEffectSource, String issuingAuthority,
            LocalDate issueDate, LocalDate effectiveDate, String sourceUrl, LocalDateTime fetchedAt) {
        return db.sql("""
                INSERT INTO knowledge_snapshot
                    (id, source_id, revision_no, version_label, title, content, content_sha256,
                     obtained_via, legal_effect_status, legal_effect_source, issuing_authority,
                     issue_date, effective_date, source_url, fetched_at)
                VALUES (:id, :sourceId, :revisionNo, :versionLabel, :title, :content, :contentSha256,
                     :obtainedVia, :legalEffectStatus, :legalEffectSource, :issuingAuthority,
                     :issueDate, :effectiveDate, :sourceUrl, :fetchedAt)
                """)
                .param("id", id)
                .param("sourceId", sourceId)
                .param("revisionNo", revisionNo)
                .param("versionLabel", versionLabel)
                .param("title", title)
                .param("content", content)
                .param("contentSha256", contentSha256)
                .param("obtainedVia", obtainedVia)
                .param("legalEffectStatus", legalEffectStatus)
                .param("legalEffectSource", legalEffectSource, Types.VARCHAR)
                .param("issuingAuthority", issuingAuthority, Types.VARCHAR)
                .param("issueDate", issueDate, Types.DATE)
                .param("effectiveDate", effectiveDate, Types.DATE)
                .param("sourceUrl", sourceUrl, Types.VARCHAR)
                .param("fetchedAt", fetchedAt)
                .update();
    }

    public Optional<KnowledgeSnapshot> findSnapshotById(String id) {
        return db.sql("""
                SELECT id, source_id, revision_no, version_label, title, content, content_sha256,
                       obtained_via, publish_status, legal_effect_status, legal_effect_source,
                       source_url, fetched_at, verified_at, verified_by, published_at,
                       published_kb_version_id, rejected_at, rejected_by, rejection_reason,
                       supersedes_snapshot_id
                  FROM knowledge_snapshot WHERE id = :id
                """)
                .param("id", id)
                .query((rs, i) -> new KnowledgeSnapshot(
                        rs.getString("id"), rs.getString("source_id"), rs.getInt("revision_no"),
                        rs.getString("version_label"), rs.getString("title"), rs.getString("content"),
                        rs.getString("content_sha256"), rs.getString("obtained_via"),
                        rs.getString("publish_status"), rs.getString("legal_effect_status"),
                        rs.getString("legal_effect_source"), rs.getString("source_url"),
                        nullableDateTime(rs.getTimestamp("fetched_at")),
                        nullableDateTime(rs.getTimestamp("verified_at")),
                        rs.getString("verified_by"),
                        nullableDateTime(rs.getTimestamp("published_at")),
                        rs.getString("published_kb_version_id"),
                        nullableDateTime(rs.getTimestamp("rejected_at")),
                        rs.getString("rejected_by"), rs.getString("rejection_reason"),
                        rs.getString("supersedes_snapshot_id")))
                .optional();
    }

    /** 提交核验：PENDING_VERIFICATION → PENDING_REVIEW。 */
    public int submitVerification(String snapshotId) {
        return db.sql("""
                UPDATE knowledge_snapshot SET publish_status = 'PENDING_REVIEW'
                 WHERE id = :id AND publish_status = 'PENDING_VERIFICATION'
                """).param("id", snapshotId).update();
    }

    /** 核验通过：PENDING_REVIEW → PUBLISHED，回填发布版本/时间/核验人。 */
    public int approve(String snapshotId, String kbVersionId, String verifiedBy) {
        return db.sql("""
                UPDATE knowledge_snapshot
                   SET publish_status = 'PUBLISHED',
                       published_kb_version_id = :kbVersionId,
                       verified_at = CURRENT_TIMESTAMP(3),
                       verified_by = :verifiedBy,
                       published_at = CURRENT_TIMESTAMP(3)
                 WHERE id = :id AND publish_status = 'PENDING_REVIEW'
                """)
                .param("id", snapshotId)
                .param("kbVersionId", kbVersionId)
                .param("verifiedBy", verifiedBy)
                .update();
    }

    /** 拒绝：PENDING_VERIFICATION/PENDING_REVIEW → REJECTED，必写原因。 */
    public int reject(String snapshotId, String rejectedBy, String reason) {
        return db.sql("""
                UPDATE knowledge_snapshot
                   SET publish_status = 'REJECTED',
                       rejected_at = CURRENT_TIMESTAMP(3),
                       rejected_by = :rejectedBy,
                       rejection_reason = :reason
                 WHERE id = :id AND publish_status IN ('PENDING_VERIFICATION','PENDING_REVIEW')
                """)
                .param("id", snapshotId)
                .param("rejectedBy", rejectedBy)
                .param("reason", reason)
                .update();
    }

    /** 记录快照审核流转（审计）。 */
    public int insertSnapshotReview(String snapshotId, String action, String fromStatus,
            String toStatus, String operator, String reason, String snapshotContentSha256) {
        return db.sql("""
                INSERT INTO knowledge_snapshot_review
                    (snapshot_id, action, from_status, to_status, operator, reason, snapshot_content_sha256)
                VALUES (:snapshotId, :action, :fromStatus, :toStatus, :operator, :reason, :contentSha256)
                """)
                .param("snapshotId", snapshotId)
                .param("action", action)
                .param("fromStatus", fromStatus)
                .param("toStatus", toStatus)
                .param("operator", operator)
                .param("reason", reason, Types.VARCHAR)
                .param("contentSha256", snapshotContentSha256)
                .update();
    }

    // ── 知识切分块 ───────────────────────────────────────────────

    public int insertChunk(String snapshotId, String chunkId, String articleNo, int seqNo,
            String chunkType, String text, int charStart, int charEnd, Integer tokenCount,
            String contentSha256) {
        return db.sql("""
                INSERT INTO knowledge_chunk
                    (snapshot_id, chunk_id, article_no, seq_no, chunk_type, text, char_start,
                     char_end, token_count, content_sha256)
                VALUES (:snapshotId, :chunkId, :articleNo, :seqNo, :chunkType, :text, :charStart,
                     :charEnd, :tokenCount, :contentSha256)
                """)
                .param("snapshotId", snapshotId)
                .param("chunkId", chunkId)
                .param("articleNo", articleNo, Types.VARCHAR)
                .param("seqNo", seqNo)
                .param("chunkType", chunkType)
                .param("text", text)
                .param("charStart", charStart)
                .param("charEnd", charEnd)
                .param("tokenCount", tokenCount, Types.INTEGER)
                .param("contentSha256", contentSha256)
                .update();
    }

    public List<KnowledgeChunk> findChunksBySnapshot(String snapshotId) {
        return db.sql("""
                SELECT id, snapshot_id, chunk_id, article_no, seq_no, chunk_type, text,
                       char_start, char_end, token_count
                  FROM knowledge_chunk WHERE snapshot_id = :snapshotId ORDER BY seq_no
                """)
                .param("snapshotId", snapshotId)
                .query((rs, i) -> new KnowledgeChunk(
                        rs.getLong("id"), rs.getString("snapshot_id"), rs.getString("chunk_id"),
                        rs.getString("article_no"), rs.getInt("seq_no"), rs.getString("chunk_type"),
                        rs.getString("text"), rs.getInt("char_start"), rs.getInt("char_end"),
                        nullableInt(rs.getObject("token_count"))))
                .list();
    }

    public Optional<KnowledgeChunk> findChunkById(String snapshotId, String chunkId) {
        return db.sql("""
                SELECT id, snapshot_id, chunk_id, article_no, seq_no, chunk_type, text,
                       char_start, char_end, token_count
                  FROM knowledge_chunk WHERE snapshot_id = :snapshotId AND chunk_id = :chunkId
                """)
                .param("snapshotId", snapshotId)
                .param("chunkId", chunkId)
                .query((rs, i) -> new KnowledgeChunk(
                        rs.getLong("id"), rs.getString("snapshot_id"), rs.getString("chunk_id"),
                        rs.getString("article_no"), rs.getInt("seq_no"), rs.getString("chunk_type"),
                        rs.getString("text"), rs.getInt("char_start"), rs.getInt("char_end"),
                        nullableInt(rs.getObject("token_count"))))
                .optional();
    }

    // ── 批量查询（检索补全去 N+1；空列表直接返回，避免生成非法 IN ()） ──

    public List<KnowledgeSource> findSourcesByIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return db.sql("""
                SELECT id, source_code, title, source_type, issuing_authority, jurisdiction, source_origin
                  FROM knowledge_source WHERE id IN (:ids)
                """)
                .param("ids", ids)
                .query(SOURCE_MAPPER)
                .list();
    }

    public List<KnowledgeSnapshot> findSnapshotsByIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return db.sql("""
                SELECT id, source_id, revision_no, version_label, title, content, content_sha256,
                       obtained_via, publish_status, legal_effect_status, legal_effect_source,
                       source_url, fetched_at, verified_at, verified_by, published_at,
                       published_kb_version_id, rejected_at, rejected_by, rejection_reason,
                       supersedes_snapshot_id
                  FROM knowledge_snapshot WHERE id IN (:ids)
                """)
                .param("ids", ids)
                .query(SNAPSHOT_MAPPER)
                .list();
    }

    /** 快照列表（不含正文，按获取时间倒序，上限 limit）。 */
    public List<KnowledgeSnapshot> findSnapshots(int limit) {
        return db.sql("""
                SELECT id, source_id, revision_no, version_label, title, '' AS content, content_sha256,
                       obtained_via, publish_status, legal_effect_status, legal_effect_source,
                       source_url, fetched_at, verified_at, verified_by, published_at,
                       published_kb_version_id, rejected_at, rejected_by, rejection_reason,
                       supersedes_snapshot_id
                  FROM knowledge_snapshot ORDER BY fetched_at DESC, id DESC LIMIT :limit
                """)
                .param("limit", limit)
                .query(SNAPSHOT_MAPPER)
                .list();
    }

    public List<KnowledgeChunk> findChunksBySnapshots(List<String> snapshotIds) {
        if (snapshotIds == null || snapshotIds.isEmpty()) {
            return List.of();
        }
        return db.sql("""
                SELECT id, snapshot_id, chunk_id, article_no, seq_no, chunk_type, text,
                       char_start, char_end, token_count
                  FROM knowledge_chunk WHERE snapshot_id IN (:ids) ORDER BY snapshot_id, seq_no
                """)
                .param("ids", snapshotIds)
                .query(CHUNK_MAPPER)
                .list();
    }

    // ── 知识库版本 ───────────────────────────────────────────────

    public int insertKbVersion(String id, String versionLabel, String status,
            String embeddingModel, String embeddingModelVersion, String chunkConfig,
            String retrievalConfig) {
        return db.sql("""
                INSERT INTO knowledge_base_version
                    (id, version_label, status, embedding_model, embedding_model_version,
                     chunk_config, retrieval_config)
                VALUES (:id, :versionLabel, :status, :embeddingModel, :embeddingModelVersion,
                     :chunkConfig, :retrievalConfig)
                """)
                .param("id", id)
                .param("versionLabel", versionLabel)
                .param("status", status)
                .param("embeddingModel", embeddingModel)
                .param("embeddingModelVersion", embeddingModelVersion)
                .param("chunkConfig", chunkConfig)
                .param("retrievalConfig", retrievalConfig)
                .update();
    }

    public int insertVersionItem(String kbVersionId, String snapshotId, String snapshotContentSha256) {
        return db.sql("""
                INSERT INTO knowledge_base_version_item
                    (kb_version_id, snapshot_id, snapshot_content_sha256)
                VALUES (:kbVersionId, :snapshotId, :contentSha256)
                """)
                .param("kbVersionId", kbVersionId)
                .param("snapshotId", snapshotId)
                .param("contentSha256", snapshotContentSha256)
                .update();
    }

    public List<VersionItem> findVersionItems(String kbVersionId) {
        return db.sql("""
                SELECT kb_version_id, snapshot_id, snapshot_content_sha256
                  FROM knowledge_base_version_item WHERE kb_version_id = :id
                 ORDER BY snapshot_id
                """)
                .param("id", kbVersionId)
                .query((rs, i) -> new VersionItem(
                        rs.getString("kb_version_id"), rs.getString("snapshot_id"),
                        rs.getString("snapshot_content_sha256")))
                .list();
    }

    /** 快照是否属于指定知识库版本成员（KB 引用/补读越权校验）。 */
    public boolean isKbVersionMember(String kbVersionId, String snapshotId) {
        Integer count = db.sql("""
                SELECT COUNT(*) FROM knowledge_base_version_item
                 WHERE kb_version_id = :kbVersionId AND snapshot_id = :snapshotId
                """)
                .param("kbVersionId", kbVersionId)
                .param("snapshotId", snapshotId)
                .query(Integer.class)
                .single();
        return count != null && count > 0;
    }

    public Optional<KnowledgeBaseVersion> findKbVersionById(String id) {
        return findKbVersionById(id, false);
    }

    public Optional<KnowledgeBaseVersion> findKbVersionById(String id, boolean forUpdate) {
        return db.sql("""
                SELECT id, version_label, status, embedding_model, embedding_model_version,
                       chunk_config, retrieval_config, chroma_collection, snapshot_count, chunk_count,
                       index_degraded
                  FROM knowledge_base_version WHERE id = :id
                """ + (forUpdate ? " FOR UPDATE" : ""))
                .param("id", id)
                .query((rs, i) -> new KnowledgeBaseVersion(
                        rs.getString("id"), rs.getString("version_label"), rs.getString("status"),
                        rs.getString("embedding_model"), rs.getString("embedding_model_version"),
                        rs.getString("chunk_config"), rs.getString("retrieval_config"),
                        rs.getString("chroma_collection"),
                        nullableInt(rs.getObject("snapshot_count")),
                        nullableInt(rs.getObject("chunk_count")),
                        rs.getBoolean("index_degraded")))
                .optional();
    }

    /** 当前 ACTIVE 知识库版本 id（生成列+唯一索引保证至多一个）。 */
    public Optional<String> findActiveKbVersionId() {
        return db.sql("SELECT id FROM knowledge_base_version WHERE status = 'ACTIVE' LIMIT 1")
                .query(String.class)
                .optional();
    }

    /** 知识库版本列表（按创建时间倒序）。 */
    public List<KnowledgeBaseVersion> findKbVersions() {
        return db.sql("""
                SELECT id, version_label, status, embedding_model, embedding_model_version,
                       chunk_config, retrieval_config, chroma_collection, snapshot_count, chunk_count,
                       index_degraded, activated_at
                  FROM knowledge_base_version ORDER BY created_at DESC, id DESC
                """)
                .query((rs, i) -> new KnowledgeBaseVersion(
                        rs.getString("id"), rs.getString("version_label"), rs.getString("status"),
                        rs.getString("embedding_model"), rs.getString("embedding_model_version"),
                        rs.getString("chunk_config"), rs.getString("retrieval_config"),
                        rs.getString("chroma_collection"),
                        nullableInt(rs.getObject("snapshot_count")),
                        nullableInt(rs.getObject("chunk_count")),
                        rs.getBoolean("index_degraded")))
                .list();
    }

    /** 锁定版本并检查成员后，清空上次验证结果并开始构建。 */
    public void startBuild(String id) {
        db.sql("""
                UPDATE knowledge_base_version
                   SET status = 'BUILDING', failure_reason = NULL,
                       validation_status = 'NOT_RUN', validation_details = NULL
                 WHERE id = :id
                """)
                .param("id", id)
                .update();
    }

    /** 将上次进程退出时中断的构建交回现有重试入口。 */
    public int failInterruptedBuilds() {
        return db.sql("""
                UPDATE knowledge_base_version
                   SET status = 'FAILED', failure_reason = '服务重启前索引构建中断，可重试'
                 WHERE status = 'BUILDING'
                """)
                .update();
    }

    /** 更新版本状态（乐观锁 WHERE status = from）。 */
    public int updateKbVersionStatus(String id, String fromStatus, String toStatus) {
        return db.sql("""
                UPDATE knowledge_base_version SET status = :toStatus
                 WHERE id = :id AND status = :fromStatus
                """)
                .param("id", id)
                .param("fromStatus", fromStatus)
                .param("toStatus", toStatus)
                .update();
    }

    /** 激活版本：同事务内旧 ACTIVE → RETIRED + 新 VALIDATED → ACTIVE（uk_kbv_single_active 兜底）。 */
    public void activateKbVersion(String id, String activatedBy) {
        db.sql("UPDATE knowledge_base_version SET status = 'RETIRED', retired_at = CURRENT_TIMESTAMP(3) "
                + "WHERE status = 'ACTIVE' AND id <> :id")
                .param("id", id)
                .update();
        db.sql("""
                UPDATE knowledge_base_version
                   SET status = 'ACTIVE', activated_at = CURRENT_TIMESTAMP(3), activated_by = :activatedBy
                 WHERE id = :id AND status = 'VALIDATED'
                """)
                .param("id", id)
                .param("activatedBy", activatedBy)
                .update();
    }

    /** 回填索引构建结果（chroma_collection + 计数 + index_built_at + 实际加载模型 + 降级标识）。 */
    public int markBuilt(String id, String chromaCollection, int snapshotCount, int chunkCount,
            String embeddingModel, String embeddingModelVersion, boolean indexDegraded) {
        return db.sql("""
                UPDATE knowledge_base_version
                   SET chroma_collection = :collection, snapshot_count = :snapshotCount,
                       chunk_count = :chunkCount, index_built_at = CURRENT_TIMESTAMP(3),
                       embedding_model = :embeddingModel,
                       embedding_model_version = :embeddingModelVersion,
                       index_degraded = :indexDegraded
                 WHERE id = :id
                """)
                .param("id", id)
                .param("collection", chromaCollection)
                .param("snapshotCount", snapshotCount)
                .param("chunkCount", chunkCount)
                .param("embeddingModel", embeddingModel)
                .param("embeddingModelVersion", embeddingModelVersion)
                .param("indexDegraded", indexDegraded)
                .update();
    }

    /** 回填验证结果。 */
    public int markValidated(String id, String validationStatus, String validationDetails) {
        return db.sql("""
                UPDATE knowledge_base_version
                   SET validation_status = :validationStatus, validation_details = :validationDetails
                 WHERE id = :id
                """)
                .param("id", id)
                .param("validationStatus", validationStatus)
                .param("validationDetails", validationDetails, Types.VARCHAR)
                .update();
    }

    /** 标记构建失败（写原因）。仅 BUILDING 中间态可转 FAILED，避免覆盖终态。 */
    public int markFailed(String id, String failureReason) {
        return db.sql("""
                UPDATE knowledge_base_version SET status = 'FAILED', failure_reason = :reason
                 WHERE id = :id AND status = 'BUILDING'
                """)
                .param("id", id)
                .param("reason", failureReason)
                .update();
    }

    // ── 来源监测（M3-3） ─────────────────────────────────────────

    /** 已启用监测的官方来源（is_enabled=1）。 */
    public record OfficialSource(String id, String sourceCode, String name, String domain,
            String baseUrl, String allowedPathPattern, String searchUrl, String issuingAuthority) {}

    /** 知识来源与官方来源登记的关联信息（模拟变化用）。 */
    public record KnowledgeSourceRef(String id, String officialSourceId, String title, String sourceType) {}

    public List<OfficialSource> findEnabledOfficialSources() {
        return db.sql("""
                SELECT id, source_code, name, domain, base_url, allowed_path_pattern, search_url, issuing_authority
                  FROM official_source_registry WHERE is_enabled = 1
                """)
                .query((rs, i) -> new OfficialSource(
                        rs.getString("id"), rs.getString("source_code"), rs.getString("name"),
                        rs.getString("domain"), rs.getString("base_url"),
                        rs.getString("allowed_path_pattern"), rs.getString("search_url"),
                        rs.getString("issuing_authority")))
                .list();
    }

    /** 按官方来源登记 id 查关联的知识来源（仅一处，避免歧义）。 */
    public Optional<String> findKnowledgeSourceIdByOfficialSource(String officialSourceId) {
        return db.sql("SELECT id FROM knowledge_source WHERE official_source_id = :id LIMIT 1")
                .param("id", officialSourceId)
                .query(String.class)
                .optional();
    }

    /** 按知识来源 code 查关联信息（id + 官方来源登记 id + 标题 + 来源类型）。 */
    public Optional<KnowledgeSourceRef> findSourceRefByCode(String sourceCode) {
        return db.sql("""
                SELECT id, official_source_id, title, source_type FROM knowledge_source
                 WHERE source_code = :code
                """)
                .param("code", sourceCode)
                .query((rs, i) -> new KnowledgeSourceRef(
                        rs.getString("id"), rs.getString("official_source_id"),
                        rs.getString("title"), rs.getString("source_type")))
                .optional();
    }

    /** 查知识来源最新快照的正文摘要（作为来源监测的 previous_content_sha256）。 */
    public Optional<String> findLatestSnapshotSha(String knowledgeSourceId) {
        return db.sql("""
                SELECT content_sha256 FROM knowledge_snapshot
                 WHERE source_id = :id ORDER BY revision_no DESC LIMIT 1
                """)
                .param("id", knowledgeSourceId)
                .query(String.class)
                .optional();
    }

    /** 插入官方来源检查记录（NO_CHANGE / CHANGED / FAILED，受 CHECK 约束）。 */
    public int insertSourceCheck(String id, String officialSourceId, String knowledgeSourceId,
            String checkedUrl, String status, Integer httpStatus, String contentSha256,
            String previousContentSha256, String snapshotId, String errorMessage, Integer elapsedMs) {
        return db.sql("""
                INSERT INTO official_source_check
                    (id, official_source_id, knowledge_source_id, checked_url, status, http_status,
                     content_sha256, previous_content_sha256, snapshot_id, error_message, elapsed_ms)
                VALUES (:id, :officialSourceId, :knowledgeSourceId, :checkedUrl, :status, :httpStatus,
                     :contentSha256, :previousContentSha256, :snapshotId, :errorMessage, :elapsedMs)
                """)
                .param("id", id)
                .param("officialSourceId", officialSourceId)
                .param("knowledgeSourceId", knowledgeSourceId, Types.VARCHAR)
                .param("checkedUrl", checkedUrl, Types.VARCHAR)
                .param("status", status)
                .param("httpStatus", httpStatus, Types.INTEGER)
                .param("contentSha256", contentSha256, Types.VARCHAR)
                .param("previousContentSha256", previousContentSha256, Types.VARCHAR)
                .param("snapshotId", snapshotId, Types.VARCHAR)
                .param("errorMessage", errorMessage, Types.VARCHAR)
                .param("elapsedMs", elapsedMs, Types.INTEGER)
                .update();
    }

    /** 更新来源最后检查时间与结果（失败保留旧 ACTIVE 版本，仅记录时间与错误）。 */
    public int updateSourceLastCheck(String officialSourceId, boolean success, String error) {
        return db.sql("""
                UPDATE official_source_registry
                   SET last_checked_at = CURRENT_TIMESTAMP(3),
                       last_success_at = CASE WHEN :success THEN CURRENT_TIMESTAMP(3) ELSE last_success_at END,
                       last_error = :error
                 WHERE id = :id
                """)
                .param("success", success)
                .param("error", error, Types.VARCHAR)
                .param("id", officialSourceId)
                .update();
    }

    private static Integer nullableInt(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    private static LocalDateTime nullableDateTime(java.sql.Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
