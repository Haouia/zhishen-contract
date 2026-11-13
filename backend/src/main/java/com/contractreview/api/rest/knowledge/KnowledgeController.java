package com.contractreview.api.rest.knowledge;

import com.contractreview.service.KnowledgeService;
import com.contractreview.service.SourceMonitorService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 知识业务 API（T3.2 + T3.3 版本创建）。
 *
 * <p>资料登记、快照导入与发布流转、知识库版本创建。枚举取值以 SQL 为准
 * （{@code source_origin}/{@code obtained_via}/{@code source_type}）。</p>
 */
@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeController {

    /** 来源登记请求。 */
    public record SourceRequest(String sourceCode, String title, String sourceType,
            String issuingAuthority, String jurisdiction, String sourceOrigin) {}

    /** 快照导入请求（内容经 Python 切分草案后由 Java 落库）。 */
    public record SnapshotImportRequest(String sourceCode, String title, String content,
            String sourceType, String obtainedVia, String legalEffectStatus,
            String legalEffectSource, String issuingAuthority, LocalDate issueDate,
            LocalDate effectiveDate, String sourceUrl, String supersedesSnapshotId) {}

    /** 提交/核验请求。 */
    public record TransitionRequest(String operator, String reason) {}

    /** 核验通过请求（绑定目标知识库版本）。 */
    public record ApproveRequest(String kbVersionId, String operator) {}

    /** 知识库版本创建请求（成员快照将核验通过并纳入）。 */
    public record VersionRequest(String versionLabel, String embeddingModel,
            String embeddingModelVersion, String chunkConfig, String retrievalConfig,
            List<String> snapshotIds, String operator) {}

    /** 激活请求。 */
    public record ActivateRequest(String operator) {}

    /** 知识检索请求。 */
    public record RetrieveRequest(String query, String kbVersionId, Integer topK) {}

    /** 模拟来源变化请求（M3-3，SIMULATED）。 */
    public record SimulateChangeRequest(String content) {}

    private final KnowledgeService knowledgeService;
    private final SourceMonitorService sourceMonitorService;

    public KnowledgeController(KnowledgeService knowledgeService,
            SourceMonitorService sourceMonitorService) {
        this.knowledgeService = knowledgeService;
        this.sourceMonitorService = sourceMonitorService;
    }

    /** 登记知识来源。 */
    @PostMapping("/sources")
    public KnowledgeService.SourceResult registerSource(@RequestBody SourceRequest request) {
        return knowledgeService.registerSource(request.sourceCode(), request.title(),
                request.sourceType(), request.issuingAuthority(), request.jurisdiction(),
                request.sourceOrigin());
    }

    /** 来源详情。 */
    @GetMapping("/sources/{id}")
    public Map<String, Object> getSource(@PathVariable("id") String sourceId) {
        return knowledgeService.getSource(sourceId);
    }

    /** 来源列表（UI 展示，倒序，上限 200）。 */
    @GetMapping("/sources")
    public List<Map<String, Object>> listSources() {
        return knowledgeService.listSources(200);
    }

    /** 快照列表（UI 展示，倒序，不含正文，上限 200）。 */
    @GetMapping("/snapshots")
    public List<Map<String, Object>> listSnapshots() {
        return knowledgeService.listSnapshots(200);
    }

    /** 导入知识快照（PENDING_VERIFICATION 起步，幂等）。 */
    @PostMapping("/snapshots/import")
    public KnowledgeService.SnapshotResult importSnapshot(@RequestBody SnapshotImportRequest request) {
        return knowledgeService.importSnapshot(request.sourceCode(), request.title(),
                request.content(), request.sourceType(), request.obtainedVia(),
                request.legalEffectStatus(), request.legalEffectSource(), request.issuingAuthority(),
                request.issueDate(), request.effectiveDate(), request.sourceUrl(),
                request.supersedesSnapshotId());
    }

    /** 快照详情（含 chunk 草案）。 */
    @GetMapping("/snapshots/{id}")
    public Map<String, Object> getSnapshot(@PathVariable("id") String snapshotId) {
        return knowledgeService.getSnapshot(snapshotId);
    }

    /** 提交核验：PENDING_VERIFICATION → PENDING_REVIEW。 */
    @PostMapping("/snapshots/{id}/submit")
    public KnowledgeService.SnapshotResult submit(@PathVariable("id") String snapshotId,
            @RequestBody TransitionRequest request) {
        return knowledgeService.submitSnapshot(snapshotId, request.operator());
    }

    /** 核验通过：PENDING_REVIEW → PUBLISHED（绑定知识库版本）。 */
    @PostMapping("/snapshots/{id}/approve")
    public KnowledgeService.SnapshotResult approve(@PathVariable("id") String snapshotId,
            @RequestBody ApproveRequest request) {
        return knowledgeService.approveSnapshot(snapshotId, request.kbVersionId(),
                request.operator());
    }

    /** 拒绝：→ REJECTED（必写原因）。 */
    @PostMapping("/snapshots/{id}/reject")
    public KnowledgeService.SnapshotResult reject(@PathVariable("id") String snapshotId,
            @RequestBody TransitionRequest request) {
        return knowledgeService.rejectSnapshot(snapshotId, request.operator(), request.reason());
    }

    /** 创建 DRAFT 知识库版本（含成员快照核验通过）。 */
    @PostMapping("/versions")
    public KnowledgeService.VersionResult createVersion(@RequestBody VersionRequest request) {
        return knowledgeService.createVersion(request.versionLabel(), request.embeddingModel(),
                request.embeddingModelVersion(), request.chunkConfig(), request.retrievalConfig(),
                request.snapshotIds(), request.operator());
    }

    /** 版本详情（含成员快照）。 */
    @GetMapping("/versions/{id}")
    public Map<String, Object> getVersion(@PathVariable("id") String versionId) {
        return knowledgeService.getVersion(versionId);
    }

    /** 知识库版本列表（UI 展示，倒序）。 */
    @GetMapping("/versions")
    public List<Map<String, Object>> listVersions() {
        return knowledgeService.listVersions();
    }

    /** 构建索引：DRAFT → BUILDING → VALIDATED/FAILED。 */
    @PostMapping("/versions/{id}/build")
    public KnowledgeService.VersionResult build(@PathVariable("id") String versionId) {
        return knowledgeService.buildVersion(versionId);
    }

    /** 激活版本：旧 ACTIVE → RETIRED，新 VALIDATED → ACTIVE。 */
    @PostMapping("/versions/{id}/activate")
    public KnowledgeService.VersionResult activate(@PathVariable("id") String versionId,
            @RequestBody ActivateRequest request) {
        return knowledgeService.activateVersion(versionId, request.operator());
    }

    /** 知识库检索（F2）。topK 钳制到 [1,20]，与 Python 侧 {@code le=20} 约定对齐。 */
    @PostMapping("/retrieve")
    public Map<String, Object> retrieve(@RequestBody RetrieveRequest request) {
        int requested = request.topK() == null ? 5 : request.topK();
        int topK = Math.max(1, Math.min(20, requested));
        return knowledgeService.retrieveKb(request.query(), request.kbVersionId(), topK);
    }

    /** 手动触发来源监测（M3-3，模拟 official_source_check；返回 NO_CHANGE/CHANGED/FAILED 汇总）。 */
    @PostMapping("/sources/check")
    public Map<String, Object> checkSources() {
        return sourceMonitorService.runSourceChecks();
    }

    /** 模拟来源变化（M3-3，SIMULATED）：记录 CHANGED + 生成 PENDING_VERIFICATION 快照，不自动发布。 */
    @PostMapping("/sources/{sourceCode}/simulate-change")
    public Map<String, Object> simulateChange(@PathVariable String sourceCode,
            @RequestBody SimulateChangeRequest request) {
        return sourceMonitorService.simulateSourceChange(sourceCode, request.content());
    }
}
