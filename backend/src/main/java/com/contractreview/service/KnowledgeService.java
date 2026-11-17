package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.IdempotencyService;
import com.contractreview.common.IdempotencyService.Claim;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.persistence.KnowledgeRepository;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeBaseVersion;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeChunk;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeSnapshot;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeSource;
import com.contractreview.python.PythonClient;
import com.contractreview.python.PythonClient.KnowledgeParseResult;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 知识服务（T3.2 + T3.3 版本创建）。
 *
 * <p>资料登记 → 快照导入（Python 切分草案 → Java 落 snapshot + chunk，幂等
 * {@code IMPORT_KNOWLEDGE_SNAPSHOT}）→ {@code PENDING_VERIFICATION → PENDING_REVIEW
 * → PUBLISHED|REJECTED} 状态流转；DRAFT 版本创建供快照发布绑定。</p>
 *
 * <p>已发布快照不可原地修改（触发器）；PUBLISHED 必须绑定 {@code published_kb_version_id}
 * （{@code chk_ksn_published}），因此核验通过 {@code approve} 需先有目标知识库版本。</p>
 */
@Service
@DependsOnDatabaseInitialization
public class KnowledgeService {

    /** 来源登记结果。 */
    public record SourceResult(String sourceId, String sourceCode, String title, String sourceType) {}

    /** 快照操作结果。 */
    public record SnapshotResult(String snapshotId, String sourceId, int revisionNo,
            String versionLabel, String publishStatus, String contentSha256, int chunkCount) {}

    /** 知识库版本创建结果。 */
    public record VersionResult(String versionId, String versionLabel, String status) {}

    private record BuildInput(KnowledgeBaseVersion version, List<Map<String, Object>> chunks) {}

    private static final String IMPORT_SCOPE = "IMPORT_KNOWLEDGE_SNAPSHOT";

    private final KnowledgeRepository knowledgeRepository;
    private final PythonClient pythonClient;
    private final RequestFingerprint fingerprint;
    private final IdempotencyService idempotencyService;
    private final KnowledgeHitResolver hitResolver;
    private final TransactionTemplate tx;

    public KnowledgeService(KnowledgeRepository knowledgeRepository, PythonClient pythonClient,
            RequestFingerprint fingerprint, IdempotencyService idempotencyService,
            KnowledgeHitResolver hitResolver, PlatformTransactionManager transactionManager) {
        this.knowledgeRepository = knowledgeRepository;
        this.pythonClient = pythonClient;
        this.fingerprint = fingerprint;
        this.idempotencyService = idempotencyService;
        this.hitResolver = hitResolver;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @PostConstruct
    void recoverInterruptedBuilds() {
        // shortcut: 单 Java 实例在接收请求前恢复，部署多个实例时须按构建租约识别遗留任务。
        knowledgeRepository.failInterruptedBuilds();
    }

    // ── 资料登记 ───────────────────────────────────────────────

    public SourceResult registerSource(String sourceCode, String title, String sourceType,
            String issuingAuthority, String jurisdiction, String sourceOrigin) {
        if (sourceCode == null || sourceCode.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "来源编码 sourceCode 必填");
        }
        if (title == null || title.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "来源标题 title 必填");
        }
        knowledgeRepository.findSourceByCode(sourceCode).ifPresent(existing -> {
            throw new ConflictException(ErrorCode.CONFLICT, "来源编码已存在：" + sourceCode);
        });
        String id = UUID.randomUUID().toString();
        knowledgeRepository.insertSource(id, sourceCode, title, sourceType, issuingAuthority,
                jurisdiction, sourceOrigin);
        return new SourceResult(id, sourceCode, title, sourceType);
    }

    // ── 快照导入与发布流转 ─────────────────────────────────────

    public SnapshotResult importSnapshot(String sourceCode, String title, String content,
            String sourceType, String obtainedVia, String legalEffectStatus,
            String legalEffectSource, String issuingAuthority, LocalDate issueDate,
            LocalDate effectiveDate, String sourceUrl, String supersedesSnapshotId) {
        KnowledgeSource source = knowledgeRepository.findSourceByCode(sourceCode)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND,
                        "来源编码不存在，请先登记：" + sourceCode));
        String effectiveTitle = (title == null || title.isBlank()) ? source.title() : title;
        String obtained = obtainedVia == null ? "MANUAL_IMPORT" : obtainedVia;
        String effectStatus = legalEffectStatus == null ? "UNKNOWN" : legalEffectStatus;

        // 解析与切分草案在事务外完成（纯读，不持连接）
        KnowledgeParseResult parsed = pythonClient.parseKnowledgeText(effectiveTitle, content,
                sourceType == null ? "OTHER" : sourceType);

        // 幂等：同一内容重复导入复用既有快照（scope=IMPORT_KNOWLEDGE_SNAPSHOT）
        String newId = UUID.randomUUID().toString();
        Claim claim = idempotencyService.claimOrCreate(IMPORT_SCOPE, parsed.contentSha256(),
                parsed.contentSha256(), "knowledge_snapshot", newId);
        if (claim.existed()) {
            return snapshotOf(claim.resourceId(), source.id());
        }

        try {
            return tx.execute(status -> {
                SnapshotResult result = persistSnapshot(source, effectiveTitle, parsed, obtained,
                        effectStatus, legalEffectSource, issuingAuthority, issueDate, effectiveDate,
                        sourceUrl, supersedesSnapshotId, claim.resourceId());
                // 业务落库与幂等完成同一事务：要么都成功，要么都回滚
                idempotencyService.complete(IMPORT_SCOPE, parsed.contentSha256(), claim.resourceId());
                return result;
            });
        } catch (RuntimeException e) {
            // 事务已回滚：把领取记录标记 FAILED，允许同内容重试（否则永久卡在 IN_PROGRESS）
            idempotencyService.markFailed(IMPORT_SCOPE, parsed.contentSha256());
            throw e;
        }
    }

    /** 提交核验：PENDING_VERIFICATION → PENDING_REVIEW。 */
    public SnapshotResult submitSnapshot(String snapshotId, String operator) {
        KnowledgeSnapshot snapshot = requireSnapshot(snapshotId);
        requireStatus(snapshot, "PENDING_VERIFICATION", "仅待核验快照可提交");
        int changed = knowledgeRepository.submitVerification(snapshotId);
        if (changed == 0) {
            throw new ConflictException(ErrorCode.CONFLICT, "快照状态已变化，提交核验失败：" + snapshotId);
        }
        knowledgeRepository.insertSnapshotReview(snapshotId, "SUBMIT_VERIFICATION",
                "PENDING_VERIFICATION", "PENDING_REVIEW", operator, null, snapshot.contentSha256());
        return snapshotOf(snapshotId, snapshot.sourceId());
    }

    /** 核验通过：PENDING_REVIEW → PUBLISHED，与加入 DRAFT 版本同事务。 */
    public SnapshotResult approveSnapshot(String snapshotId, String kbVersionId, String operator) {
        return tx.execute(status -> {
            KnowledgeBaseVersion version = requireVersion(kbVersionId, true);
            if (!"DRAFT".equals(version.status())) {
                throw new ConflictException(ErrorCode.CONFLICT, "仅 DRAFT 版本可加入快照");
            }
            KnowledgeSnapshot snapshot = requireSnapshot(snapshotId);
            publishSnapshot(snapshot, kbVersionId, operator == null ? "system" : operator);
            knowledgeRepository.insertVersionItem(kbVersionId, snapshotId, snapshot.contentSha256());
            return snapshotOf(snapshotId, snapshot.sourceId());
        });
    }

    private void publishSnapshot(KnowledgeSnapshot snapshot, String kbVersionId, String operator) {
        requireStatus(snapshot, "PENDING_REVIEW", "仅待人工复核快照可核验通过");
        int changed = knowledgeRepository.approve(snapshot.id(), kbVersionId, operator);
        if (changed == 0) {
            throw new ConflictException(ErrorCode.CONFLICT, "快照状态已变化，核验通过失败：" + snapshot.id());
        }
        knowledgeRepository.insertSnapshotReview(snapshot.id(), "APPROVE", "PENDING_REVIEW",
                "PUBLISHED", operator, null, snapshot.contentSha256());
    }

    /** 拒绝：PENDING_VERIFICATION/PENDING_REVIEW → REJECTED，必写原因。 */
    public SnapshotResult rejectSnapshot(String snapshotId, String operator, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "拒绝必须填写原因");
        }
        KnowledgeSnapshot snapshot = requireSnapshot(snapshotId);
        if (!snapshot.publishStatus().equals("PENDING_VERIFICATION")
                && !snapshot.publishStatus().equals("PENDING_REVIEW")) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "仅待核验/待复核快照可拒绝，当前状态：" + snapshot.publishStatus());
        }
        String from = snapshot.publishStatus();
        int changed = knowledgeRepository.reject(snapshotId, operator, reason);
        if (changed == 0) {
            throw new ConflictException(ErrorCode.CONFLICT, "快照状态已变化，拒绝失败：" + snapshotId);
        }
        knowledgeRepository.insertSnapshotReview(snapshotId, "REJECT", from, "REJECTED",
                operator, reason, snapshot.contentSha256());
        return snapshotOf(snapshotId, snapshot.sourceId());
    }

    // ── 知识库版本创建/构建/激活（T3.3） ──────────────────────

    /** 创建 DRAFT 版本：发布待复核快照，复用既有已发布快照（同一事务）。 */
    public VersionResult createVersion(String versionLabel, String embeddingModel,
            String embeddingModelVersion, String chunkConfig, String retrievalConfig,
            List<String> snapshotIds, String operator) {
        if (versionLabel == null || versionLabel.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "版本标签 versionLabel 必填");
        }
        List<String> ids = snapshotIds == null ? List.of() : snapshotIds;
        if (ids.stream().distinct().count() != ids.size()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "版本成员快照不能重复");
        }
        String by = operator == null ? "system" : operator;
        String id = UUID.randomUUID().toString();
        return tx.execute(status -> {
            knowledgeRepository.insertKbVersion(id, versionLabel, "DRAFT",
                    embeddingModel == null ? "BAAI/bge-small-zh-v1.5" : embeddingModel,
                    embeddingModelVersion == null ? "bge-small-zh-v1.5" : embeddingModelVersion,
                    chunkConfig == null ? "{}" : chunkConfig,
                    retrievalConfig == null ? "{}" : retrievalConfig);
            for (String snapshotId : ids) {
                KnowledgeSnapshot snap = requireSnapshot(snapshotId);
                if (!"PUBLISHED".equals(snap.publishStatus())) {
                    publishSnapshot(snap, id, by);
                }
                knowledgeRepository.insertVersionItem(id, snapshotId, snap.contentSha256());
            }
            return new VersionResult(id, versionLabel, "DRAFT");
        });
    }

    /** 构建索引：成员 chunk → Python 构建 → 抽样对账 → VALIDATED 或 FAILED。 */
    public VersionResult buildVersion(String versionId) {
        BuildInput input = tx.execute(status -> {
            KnowledgeBaseVersion version = requireVersion(versionId, true);
            if (!"DRAFT".equals(version.status()) && !"FAILED".equals(version.status())) {
                throw new ConflictException(ErrorCode.CONFLICT,
                        "仅 DRAFT 或 FAILED 版本可构建，当前：" + version.status());
            }
            List<Map<String, Object>> chunks = assembleChunks(versionId);
            if (chunks.isEmpty()) {
                throw new ConflictException(ErrorCode.VALIDATION_ERROR, "版本无成员 chunk，无法构建索引");
            }
            knowledgeRepository.startBuild(versionId);
            return new BuildInput(version, chunks);
        });

        KnowledgeBaseVersion version = input.version();
        List<Map<String, Object>> chunks = input.chunks();
        String stage = "索引构建";
        try {
            PythonClient.KbBuildResult built = pythonClient.kbBuild(versionId, version.versionLabel(),
                    version.embeddingModel(), version.embeddingModelVersion(), chunks);
            knowledgeRepository.markBuilt(versionId, built.collection(),
                    countSnapshots(versionId), built.chunkCount(),
                    built.modelName(), built.modelVersion(), built.degraded());

            stage = "索引验证";
            List<Map<String, Object>> samples = chunks.stream().limit(3)
                    .map(c -> Map.of("docId", c.get("docId"), "text", c.get("text")))
                    .toList();
            PythonClient.KbValidateResult validated = pythonClient.kbValidate(versionId, version.versionLabel(), samples);
            return tx.execute(status -> {
                knowledgeRepository.markValidated(versionId, validated.validationStatus(), validated.details());
                if ("PASSED".equals(validated.validationStatus())) {
                    knowledgeRepository.updateKbVersionStatus(versionId, "BUILDING", "VALIDATED");
                } else {
                    knowledgeRepository.markFailed(versionId, "索引验证未通过");
                }
                return versionResult(requireVersion(versionId));
            });
        } catch (RuntimeException e) {
            String reason = stage + "失败：" + e.getMessage();
            knowledgeRepository.markFailed(versionId, reason.substring(0, Math.min(reason.length(), 1000)));
            throw e;
        }
    }

    /** 激活版本：事务内旧 ACTIVE → RETIRED，新 VALIDATED → ACTIVE。 */
    public VersionResult activateVersion(String versionId, String operator) {
        KnowledgeBaseVersion version = requireVersion(versionId);
        if (!"VALIDATED".equals(version.status())) {
            throw new ConflictException(ErrorCode.CONFLICT, "仅 VALIDATED 版本可激活，当前：" + version.status());
        }
        return tx.execute(status -> {
            knowledgeRepository.activateKbVersion(versionId, operator == null ? "system" : operator);
            return versionResult(requireVersion(versionId));
        });
    }

    public Map<String, Object> getVersion(String versionId) {
        KnowledgeBaseVersion version = requireVersion(versionId);
        Map<String, Object> result = versionSummary(version);
        result.put("items", knowledgeRepository.findVersionItems(versionId).stream()
                .map(item -> Map.<String, Object>of("snapshotId", item.snapshotId(),
                        "snapshotContentSha256", item.snapshotContentSha256()))
                .toList());
        return result;
    }

    // ── 构建辅助 ───────────────────────────────────────────────

    /**
     * 组装版本成员 chunk（固定 3 次批量查询，避免按成员数线性放大）。
     *
     * <p>快照缺失仍抛 NOT_FOUND，保持与原逐条查询语义一致。</p>
     */
    private List<Map<String, Object>> assembleChunks(String versionId) {
        List<KnowledgeRepository.VersionItem> items = knowledgeRepository.findVersionItems(versionId);
        if (items.isEmpty()) {
            return List.of();
        }
        List<String> snapshotIds = items.stream()
                .map(KnowledgeRepository.VersionItem::snapshotId).toList();
        Map<String, KnowledgeSnapshot> snapshots = knowledgeRepository.findSnapshotsByIds(snapshotIds)
                .stream().collect(java.util.stream.Collectors.toMap(KnowledgeSnapshot::id,
                        java.util.function.Function.identity(), (a, b) -> a));
        Map<String, KnowledgeSource> sources = knowledgeRepository
                .findSourcesByIds(snapshots.values().stream().map(KnowledgeSnapshot::sourceId).toList())
                .stream().collect(java.util.stream.Collectors.toMap(KnowledgeSource::id,
                        java.util.function.Function.identity(), (a, b) -> a));
        Map<String, List<KnowledgeChunk>> chunksBySnapshot = knowledgeRepository
                .findChunksBySnapshots(snapshotIds).stream()
                .collect(java.util.stream.Collectors.groupingBy(KnowledgeChunk::snapshotId));

        List<Map<String, Object>> chunks = new ArrayList<>();
        for (KnowledgeRepository.VersionItem item : items) {
            KnowledgeSnapshot snapshot = snapshots.get(item.snapshotId());
            if (snapshot == null) {
                throw new ConflictException(ErrorCode.NOT_FOUND, "快照不存在：" + item.snapshotId());
            }
            KnowledgeSource source = sources.get(snapshot.sourceId());
            String sourceType = source == null ? "OTHER" : source.sourceType();
            for (KnowledgeChunk c : chunksBySnapshot.getOrDefault(item.snapshotId(), List.of())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("docId", item.snapshotId() + ":" + c.chunkId());
                m.put("text", c.text());
                m.put("sourceType", sourceType);
                m.put("sourceId", snapshot.sourceId());
                m.put("chunkId", c.chunkId());
                m.put("articleNo", c.articleNo());
                m.put("charStart", c.charStart());
                m.put("charEnd", c.charEnd());
                chunks.add(m);
            }
        }
        return chunks;
    }

    private int countSnapshots(String versionId) {
        return knowledgeRepository.findVersionItems(versionId).size();
    }

    private KnowledgeBaseVersion requireVersion(String versionId) {
        return requireVersion(versionId, false);
    }

    private KnowledgeBaseVersion requireVersion(String versionId, boolean forUpdate) {
        return knowledgeRepository.findKbVersionById(versionId, forUpdate)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND,
                        "知识库版本不存在：" + versionId));
    }

    private VersionResult versionResult(KnowledgeBaseVersion version) {
        return new VersionResult(version.id(), version.versionLabel(), version.status());
    }

    private Map<String, Object> versionSummary(KnowledgeBaseVersion version) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", version.id());
        m.put("versionLabel", version.versionLabel());
        m.put("status", version.status());
        m.put("embeddingModel", version.embeddingModel());
        m.put("embeddingModelVersion", version.embeddingModelVersion());
        m.put("indexDegraded", version.indexDegraded());
        m.put("chromaCollection", version.chromaCollection());
        m.put("snapshotCount", version.snapshotCount());
        m.put("chunkCount", version.chunkCount());
        return m;
    }

    // ── 检索（T3.4） ───────────────────────────────────────────

    /** 知识库检索：Python 融合召回 docId+分数 → Java 反查 MySQL 补全命中详情。 */
    public Map<String, Object> retrieveKb(String query, String kbVersionId, int topK) {
        if (query == null || query.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "查询 query 必填");
        }
        KnowledgeBaseVersion version = requireVersion(kbVersionId);
        if (!"ACTIVE".equals(version.status())) {
            throw new ConflictException(ErrorCode.CONFLICT, "仅 ACTIVE 知识库版本可检索，当前：" + version.status());
        }
        PythonClient.RetrieveResponse response = pythonClient.retrieve(query, "kb",
                version.versionLabel(), List.of(), topK);
        List<Map<String, Object>> hits = hitResolver.resolve(response.hits()).stream()
                .map(hitResolver::toKnowledgeHit)
                .toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("query", query);
        result.put("kbVersionId", kbVersionId);
        result.put("hits", hits);
        result.put("degraded", response.degraded());
        return result;
    }

    // ── 查询 ───────────────────────────────────────────────────

    public Map<String, Object> getSnapshot(String snapshotId) {
        KnowledgeSnapshot snapshot = requireSnapshot(snapshotId);
        Map<String, Object> result = snapshotSummary(snapshot);
        List<Map<String, Object>> chunks = new ArrayList<>();
        for (KnowledgeChunk c : knowledgeRepository.findChunksBySnapshot(snapshotId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("chunkId", c.chunkId());
            m.put("seqNo", c.seqNo());
            m.put("chunkType", c.chunkType());
            m.put("articleNo", c.articleNo());
            m.put("text", c.text());
            m.put("charStart", c.charStart());
            m.put("charEnd", c.charEnd());
            chunks.add(m);
        }
        result.put("chunks", chunks);
        return result;
    }

    public Map<String, Object> getSource(String sourceId) {
        KnowledgeSource source = knowledgeRepository.findSourceById(sourceId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "来源不存在：" + sourceId));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", source.id());
        result.put("sourceCode", source.sourceCode());
        result.put("title", source.title());
        result.put("sourceType", source.sourceType());
        result.put("issuingAuthority", source.issuingAuthority());
        result.put("jurisdiction", source.jurisdiction());
        result.put("sourceOrigin", source.sourceOrigin());
        return result;
    }

    // ── 列表（UI 展示）─────────────────────────────────────────

    /** 来源列表（倒序，上限 limit）。 */
    public List<Map<String, Object>> listSources(int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (KnowledgeSource s : knowledgeRepository.findSources(limit)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id());
            m.put("sourceCode", s.sourceCode());
            m.put("title", s.title());
            m.put("sourceType", s.sourceType());
            m.put("issuingAuthority", s.issuingAuthority());
            m.put("jurisdiction", s.jurisdiction());
            m.put("sourceOrigin", s.sourceOrigin());
            out.add(m);
        }
        return out;
    }

    /** 快照列表（倒序，不含正文；附带来源编码便于前端展示）。 */
    public List<Map<String, Object>> listSnapshots(int limit) {
        List<KnowledgeSource> sources = knowledgeRepository.findSources(limit);
        Map<String, String> codeBySourceId = new HashMap<>();
        for (KnowledgeSource s : sources) {
            codeBySourceId.put(s.id(), s.sourceCode());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (KnowledgeSnapshot s : knowledgeRepository.findSnapshots(limit)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id());
            m.put("sourceId", s.sourceId());
            m.put("sourceCode", codeBySourceId.get(s.sourceId()));
            m.put("revisionNo", s.revisionNo());
            m.put("versionLabel", s.versionLabel());
            m.put("title", s.title());
            m.put("publishStatus", s.publishStatus());
            m.put("legalEffectStatus", s.legalEffectStatus());
            m.put("obtainedVia", s.obtainedVia());
            m.put("contentSha256", s.contentSha256());
            m.put("fetchedAt", s.fetchedAt() == null ? null : s.fetchedAt().toString());
            m.put("publishedKbVersionId", s.publishedKbVersionId());
            m.put("rejectionReason", s.rejectionReason());
            out.add(m);
        }
        return out;
    }

    /** 知识库版本列表（倒序）。 */
    public List<Map<String, Object>> listVersions() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (KnowledgeBaseVersion v : knowledgeRepository.findKbVersions()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", v.id());
            m.put("versionLabel", v.versionLabel());
            m.put("status", v.status());
            m.put("embeddingModel", v.embeddingModel());
            m.put("embeddingModelVersion", v.embeddingModelVersion());
            m.put("chromaCollection", v.chromaCollection());
            m.put("snapshotCount", v.snapshotCount());
            m.put("chunkCount", v.chunkCount());
            m.put("indexDegraded", v.indexDegraded());
            out.add(m);
        }
        return out;
    }

    // ── 内部 ───────────────────────────────────────────────────

    private SnapshotResult persistSnapshot(KnowledgeSource source, String title,
            KnowledgeParseResult parsed, String obtainedVia, String legalEffectStatus,
            String legalEffectSource, String issuingAuthority, LocalDate issueDate,
            LocalDate effectiveDate, String sourceUrl, String supersedesSnapshotId,
            String snapshotId) {
        int revisionNo = knowledgeRepository.nextRevisionNo(source.id());
        String versionLabel = versionLabel(source.sourceCode(), revisionNo);
        knowledgeRepository.insertSnapshot(snapshotId, source.id(), revisionNo, versionLabel,
                title, parsed.content(), parsed.contentSha256(), obtainedVia, legalEffectStatus,
                legalEffectSource, issuingAuthority, issueDate, effectiveDate, sourceUrl,
                LocalDateTime.now());
        int seq = 1;
        for (PythonClient.KnowledgeChunk c : parsed.chunks()) {
            knowledgeRepository.insertChunk(snapshotId, c.chunkId(), c.articleNo(), seq,
                    c.chunkType(), c.text(), c.charStart(), c.charEnd(), null,
                    fingerprint.sha256Hex(c.text()));
            seq++;
        }
        return new SnapshotResult(snapshotId, source.id(), revisionNo, versionLabel,
                "PENDING_VERIFICATION", parsed.contentSha256(), seq - 1);
    }

    private SnapshotResult snapshotOf(String snapshotId, String sourceId) {
        KnowledgeSnapshot snapshot = knowledgeRepository.findSnapshotById(snapshotId)
                .orElseThrow(() -> new ConflictException(ErrorCode.INTERNAL_ERROR,
                        "幂等记录指向的快照不存在（该记录已失败，可重新导入）：" + snapshotId));
        int chunkCount = knowledgeRepository.findChunksBySnapshot(snapshotId).size();
        return new SnapshotResult(snapshot.id(), snapshot.sourceId(), snapshot.revisionNo(),
                snapshot.versionLabel(), snapshot.publishStatus(), snapshot.contentSha256(),
                chunkCount);
    }

    private KnowledgeSnapshot requireSnapshot(String snapshotId) {
        return knowledgeRepository.findSnapshotById(snapshotId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "快照不存在：" + snapshotId));
    }

    private void requireStatus(KnowledgeSnapshot snapshot, String expected, String message) {
        if (!snapshot.publishStatus().equals(expected)) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    message + "，当前状态：" + snapshot.publishStatus());
        }
    }

    private String versionLabel(String sourceCode, int revisionNo) {
        String label = sourceCode + "-v" + revisionNo;
        return label.length() <= 64 ? label : "v" + revisionNo;
    }

    private Map<String, Object> snapshotSummary(KnowledgeSnapshot snapshot) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", snapshot.id());
        m.put("sourceId", snapshot.sourceId());
        m.put("revisionNo", snapshot.revisionNo());
        m.put("versionLabel", snapshot.versionLabel());
        m.put("title", snapshot.title());
        m.put("contentSha256", snapshot.contentSha256());
        m.put("obtainedVia", snapshot.obtainedVia());
        m.put("publishStatus", snapshot.publishStatus());
        m.put("legalEffectStatus", snapshot.legalEffectStatus());
        m.put("legalEffectSource", snapshot.legalEffectSource());
        m.put("sourceUrl", snapshot.sourceUrl());
        m.put("fetchedAt", snapshot.fetchedAt());
        m.put("verifiedBy", snapshot.verifiedBy());
        m.put("verifiedAt", snapshot.verifiedAt());
        m.put("publishedAt", snapshot.publishedAt());
        m.put("publishedKbVersionId", snapshot.publishedKbVersionId());
        m.put("rejectedAt", snapshot.rejectedAt());
        m.put("rejectedBy", snapshot.rejectedBy());
        m.put("rejectionReason", snapshot.rejectionReason());
        m.put("supersedesSnapshotId", snapshot.supersedesSnapshotId());
        return m;
    }
}
