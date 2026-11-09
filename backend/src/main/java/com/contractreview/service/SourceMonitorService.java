package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.persistence.KnowledgeRepository;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeSourceRef;
import com.contractreview.persistence.KnowledgeRepository.OfficialSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 官方来源监测（M3-3，模拟 official_source_check）。
 *
 * <p>每日定时（{@code app.source-monitor.cron}，默认 02:00）仅在本服务运行且
 * {@code app.source-monitor.enabled=true} 时执行；只遍历登记且启用（is_enabled=1）的来源。
 * 检查为<b>模拟</b>（无真实网络抓取，始终标识 {@code simulated}），三路结果：</p>
 * <ul>
 *   <li>NO_CHANGE：内容无变化（默认模拟）；</li>
 *   <li>CHANGED：经 {@link #simulateSourceChange} 注入变化 → 生成 {@code PENDING_VERIFICATION}
 *       快照（<b>不自动发布</b>，后续人工核验 → PUBLISHED → 构建/验证/切换走既有链路）；</li>
 *   <li>FAILED：未配置抓取规则或未关联知识来源；保留旧 ACTIVE 版本，仅记录 last_checked_at/last_error。</li>
 * </ul>
 *
 * <p>三项独立限制：抓取大小 {@code max-fetch-bytes}、处理超时 {@code timeout}、批次
 * {@code batch-size}；不套用合同 20,000 字符上限（知识资料 500,000 字符上限由
 * {@code parse_knowledge_text} 独立强制）。</p>
 */
@Service
public class SourceMonitorService {

    private static final Logger log = LoggerFactory.getLogger(SourceMonitorService.class);

    private final KnowledgeRepository knowledgeRepository;
    private final KnowledgeService knowledgeService;
    private final boolean enabled;
    private final long maxFetchBytes;
    private final Duration timeout;
    private final int batchSize;

    public SourceMonitorService(KnowledgeRepository knowledgeRepository,
            KnowledgeService knowledgeService,
            @Value("${app.source-monitor.enabled:false}") boolean enabled,
            @Value("${app.source-monitor.max-fetch-bytes:500000}") long maxFetchBytes,
            @Value("${app.source-monitor.timeout:30s}") Duration timeout,
            @Value("${app.source-monitor.batch-size:5}") int batchSize) {
        this.knowledgeRepository = knowledgeRepository;
        this.knowledgeService = knowledgeService;
        this.enabled = enabled;
        this.maxFetchBytes = maxFetchBytes;
        this.timeout = timeout;
        this.batchSize = batchSize;
    }

    /** 每日定时检查：仅监测开启时执行，否则静默跳过。 */
    @Scheduled(cron = "${app.source-monitor.cron:0 0 2 * * *}")
    public void scheduledCheck() {
        if (!enabled) {
            return;
        }
        runSourceChecks();
    }

    /** 手动/定时触发一次来源检查（AC-FLOW-003 / 测试）。返回模拟检查汇总。 */
    public Map<String, Object> runSourceChecks() {
        List<OfficialSource> sources = knowledgeRepository.findEnabledOfficialSources();
        int noChange = 0;
        int changed = 0;
        int failed = 0;
        for (OfficialSource source : sources) {
            if (noChange + changed + failed >= batchSize) {
                break;
            }
            String result = checkSource(source);
            switch (result) {
                case "NO_CHANGE" -> noChange++;
                case "CHANGED" -> changed++;
                default -> failed++;
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("simulated", true);
        summary.put("checked", noChange + changed + failed);
        summary.put("noChange", noChange);
        summary.put("changed", changed);
        summary.put("failed", failed);
        return summary;
    }

    /** 检查单个来源（模拟）：NO_CHANGE / FAILED（未配置规则或未关联知识来源）。 */
    private String checkSource(OfficialSource source) {
        long started = System.nanoTime();
        int elapsedMs = (int) ((System.nanoTime() - started) / 1_000_000);

        String knowledgeSourceId = knowledgeRepository
                .findKnowledgeSourceIdByOfficialSource(source.id()).orElse(null);
        if (knowledgeSourceId == null) {
            record(source.id(), null, "FAILED", null, null, null, "未关联知识来源", elapsedMs);
            knowledgeRepository.updateSourceLastCheck(source.id(), false, "未关联知识来源");
            return "FAILED";
        }
        if (source.allowedPathPattern() == null || source.allowedPathPattern().isBlank()) {
            record(source.id(), knowledgeSourceId, "FAILED", null, null, null,
                    "未配置抓取规则（allowed_path_pattern）", elapsedMs);
            knowledgeRepository.updateSourceLastCheck(source.id(), false, "未配置抓取规则");
            return "FAILED";
        }
        // 模拟检查：无真实网络抓取，默认内容无变化；变化由 simulateSourceChange 注入
        String currentSha = knowledgeRepository.findLatestSnapshotSha(knowledgeSourceId).orElse(null);
        record(source.id(), knowledgeSourceId, "NO_CHANGE", null, currentSha, currentSha, null, elapsedMs);
        knowledgeRepository.updateSourceLastCheck(source.id(), true, null);
        return "NO_CHANGE";
    }

    /**
     * 模拟来源变化（SIMULATED）：记录 CHANGED 并生成 {@code PENDING_VERIFICATION} 快照，
     * <b>不自动发布</b>；旧 ACTIVE 版本保持不变，等待人工核验后走既有发布链路。
     */
    public Map<String, Object> simulateSourceChange(String sourceCode, String newContent) {
        if (sourceCode == null || sourceCode.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "来源编码 sourceCode 必填");
        }
        if (newContent == null || newContent.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "新内容不能为空");
        }
        if (newContent.getBytes(StandardCharsets.UTF_8).length > maxFetchBytes) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "抓取内容超过大小上限");
        }
        KnowledgeSourceRef ref = knowledgeRepository.findSourceRefByCode(sourceCode)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND,
                        "知识来源不存在：" + sourceCode));
        if (ref.officialSourceId() == null) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "来源未关联官方来源登记，无法模拟变化：" + sourceCode);
        }

        long started = System.nanoTime();
        String previousSha = knowledgeRepository.findLatestSnapshotSha(ref.id()).orElse(null);
        KnowledgeService.SnapshotResult snapshot = knowledgeService.importSnapshot(sourceCode,
                ref.title(), newContent, ref.sourceType() == null ? "OTHER" : ref.sourceType(),
                "OFFICIAL_CHECK", "UNKNOWN", null, null, null, null, null, null);
        int elapsedMs = (int) ((System.nanoTime() - started) / 1_000_000);

        record(ref.officialSourceId(), ref.id(), "CHANGED", snapshot.snapshotId(),
                snapshot.contentSha256(), previousSha, null, elapsedMs);
        knowledgeRepository.updateSourceLastCheck(ref.officialSourceId(), true, null);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("simulated", true);
        result.put("status", "CHANGED");
        result.put("snapshotId", snapshot.snapshotId());
        result.put("publishStatus", snapshot.publishStatus());
        result.put("previousContentSha256", previousSha);
        return result;
    }

    private void record(String officialSourceId, String knowledgeSourceId, String status,
            String snapshotId, String contentSha256, String previousContentSha256,
            String errorMessage, int elapsedMs) {
        knowledgeRepository.insertSourceCheck(UUID.randomUUID().toString(), officialSourceId,
                knowledgeSourceId, null, status, null, contentSha256, previousContentSha256,
                snapshotId, errorMessage, elapsedMs);
        log.info("来源监测（模拟）{}：source={} elapsedMs={}ms", status, officialSourceId, elapsedMs);
    }
}
