package com.contractreview.service;

import com.contractreview.persistence.KnowledgeRepository;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeChunk;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeSnapshot;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeSource;
import com.contractreview.python.PythonClient;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 知识检索命中的批量反查（C9）。
 *
 * <p>Python 只回传 {@code snapshotId:chunkId} 与 RRF 分数，详情由 Java 反查 MySQL。
 * 旧实现每个命中各查块/快照/来源（topK 命中约 3×N 次查询）；这里改为固定 3 次批量
 * IN 查询，与命中数无关，避免 topK 放大成近似 DoS。</p>
 *
 * <p>调用方各自决定响应字段形状（知识 API 与工具网关略有差异），本组件只负责解析。</p>
 */
@Component
public class KnowledgeHitResolver {

    private final KnowledgeRepository knowledgeRepository;

    public KnowledgeHitResolver(KnowledgeRepository knowledgeRepository) {
        this.knowledgeRepository = knowledgeRepository;
    }

    /** 解析后的命中：字段可能为 null（快照/块在知识库中不存在）。 */
    public record ResolvedKbHit(String docId, double score, String snapshotId, String chunkId,
            KnowledgeChunk chunk, KnowledgeSnapshot snapshot, KnowledgeSource source) {

        public String sourceType() {
            return source == null ? "OTHER" : source.sourceType();
        }
    }

    /** 批量解析命中（固定 3 次查询）。 */
    public List<ResolvedKbHit> resolve(List<PythonClient.RetrieveHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        List<String[]> parts = new ArrayList<>();
        Set<String> snapshotIds = new LinkedHashSet<>();
        for (PythonClient.RetrieveHit hit : hits) {
            String docId = hit.docId() == null ? "" : hit.docId();
            int idx = docId.indexOf(':');
            String snapshotId = idx > 0 ? docId.substring(0, idx) : null;
            String chunkId = idx > 0 ? docId.substring(idx + 1) : docId;
            parts.add(new String[] {snapshotId, chunkId});
            if (snapshotId != null) {
                snapshotIds.add(snapshotId);
            }
        }

        Map<String, KnowledgeSnapshot> snapshots = knowledgeRepository
                .findSnapshotsByIds(new ArrayList<>(snapshotIds)).stream()
                .collect(Collectors.toMap(KnowledgeSnapshot::id, Function.identity(), (a, b) -> a));
        Map<String, KnowledgeChunk> chunks = knowledgeRepository
                .findChunksBySnapshots(new ArrayList<>(snapshotIds)).stream()
                .collect(Collectors.toMap(c -> c.snapshotId() + ":" + c.chunkId(),
                        Function.identity(), (a, b) -> a));
        Set<String> sourceIds = snapshots.values().stream()
                .map(KnowledgeSnapshot::sourceId).collect(Collectors.toSet());
        Map<String, KnowledgeSource> sources = knowledgeRepository
                .findSourcesByIds(new ArrayList<>(sourceIds)).stream()
                .collect(Collectors.toMap(KnowledgeSource::id, Function.identity(), (a, b) -> a));

        List<ResolvedKbHit> out = new ArrayList<>(hits.size());
        for (int i = 0; i < hits.size(); i++) {
            String snapshotId = parts.get(i)[0];
            String chunkId = parts.get(i)[1];
            KnowledgeSnapshot snapshot = snapshotId == null ? null : snapshots.get(snapshotId);
            KnowledgeChunk chunk = snapshotId == null ? null : chunks.get(snapshotId + ":" + chunkId);
            KnowledgeSource source = snapshot == null ? null : sources.get(snapshot.sourceId());
            out.add(new ResolvedKbHit(hits.get(i).docId(), hits.get(i).score(), snapshotId, chunkId,
                    chunk, snapshot, source));
        }
        return out;
    }

    /** 知识 API（/api/knowledge/retrieve）返回形状。 */
    public Map<String, Object> toKnowledgeHit(ResolvedKbHit h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("docId", h.docId());
        m.put("score", h.score());
        m.put("sourceType", h.sourceType());
        m.put("sourceId", h.snapshot() == null ? null : h.snapshot().sourceId());
        m.put("chunkId", h.chunkId());
        m.put("articleNo", h.chunk() == null ? null : h.chunk().articleNo());
        m.put("charStart", h.chunk() == null ? null : h.chunk().charStart());
        m.put("charEnd", h.chunk() == null ? null : h.chunk().charEnd());
        m.put("text", h.chunk() == null ? null : h.chunk().text());
        return m;
    }

    /** 工具网关（retrieve_knowledge）返回形状（含 title，不含字符偏移）。 */
    public Map<String, Object> toToolHit(ResolvedKbHit h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("docId", h.docId());
        m.put("score", h.score());
        m.put("sourceType", h.sourceType());
        m.put("sourceId", h.snapshot() == null ? null : h.snapshot().sourceId());
        m.put("title", h.snapshot() == null ? null : h.snapshot().title());
        m.put("chunkId", h.chunkId());
        m.put("articleNo", h.chunk() == null ? null : h.chunk().articleNo());
        m.put("text", h.chunk() == null ? null : h.chunk().text());
        return m;
    }
}
