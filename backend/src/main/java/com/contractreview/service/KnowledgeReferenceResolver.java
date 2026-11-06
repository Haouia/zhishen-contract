package com.contractreview.service;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.persistence.KnowledgeRepository;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeChunk;
import com.contractreview.persistence.KnowledgeRepository.KnowledgeSnapshot;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识条文补读（read-reference / knowledge/reference 共用）。
 *
 * <p>输入 {@code snapshotId:chunkId}，返回该条号下全部相邻 chunk 的拼接正文。
 * 原先 GatewayController 与 ToolGatewayService 各有一份实现，逻辑漂移风险高（E2 去重）。</p>
 */
@Component
public class KnowledgeReferenceResolver {

    private final KnowledgeRepository knowledgeRepository;

    public KnowledgeReferenceResolver(KnowledgeRepository knowledgeRepository) {
        this.knowledgeRepository = knowledgeRepository;
    }

    /** 读取完整条文；{@code referenceId} 为空或格式非法时抛 VALIDATION_ERROR（不触发 NPE）。 */
    public Map<String, Object> readKb(String referenceId) {
        if (referenceId == null || referenceId.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "referenceId 必填");
        }
        int idx = referenceId.indexOf(':');
        if (idx <= 0) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "referenceId 应为 snapshotId:chunkId：" + referenceId);
        }
        String snapshotId = referenceId.substring(0, idx);
        String chunkId = referenceId.substring(idx + 1);
        KnowledgeSnapshot snapshot = knowledgeRepository.findSnapshotById(snapshotId)
                .orElseThrow(() -> new ConflictException(ErrorCode.NOT_FOUND, "快照不存在：" + snapshotId));
        List<KnowledgeChunk> chunks = knowledgeRepository.findChunksBySnapshot(snapshotId);
        String articleNo = chunks.stream().filter(c -> c.chunkId().equals(chunkId))
                .map(KnowledgeChunk::articleNo).findFirst().orElse(null);

        List<String> parts = new ArrayList<>();
        if (articleNo != null) {
            chunks.stream().filter(c -> articleNo.equals(c.articleNo()))
                    .forEach(c -> parts.add(c.text()));
        }
        if (parts.isEmpty()) {
            chunks.stream().filter(c -> c.chunkId().equals(chunkId))
                    .forEach(c -> parts.add(c.text()));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("referenceId", referenceId);
        result.put("snapshotId", snapshotId);
        result.put("chunkId", chunkId);
        result.put("articleNo", articleNo);
        result.put("title", snapshot.title());
        result.put("text", String.join("\n", parts));
        return result;
    }
}
