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
 * M1-4：补读必须携带 {@code kbVersionId}——快照须为该版本成员且 PUBLISHED，否则拒绝，
 * 防止读取未纳入当前知识库版本的任意快照/chunk。</p>
 */
@Component
public class KnowledgeReferenceResolver {

    private final KnowledgeRepository knowledgeRepository;

    public KnowledgeReferenceResolver(KnowledgeRepository knowledgeRepository) {
        this.knowledgeRepository = knowledgeRepository;
    }

    /** 读取完整条文；须命中指定知识库版本成员（PUBLISHED），否则 VALIDATION_ERROR/NOT_FOUND。 */
    public Map<String, Object> readKb(String referenceId, String kbVersionId) {
        if (referenceId == null || referenceId.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "referenceId 必填");
        }
        if (kbVersionId == null || kbVersionId.isBlank()) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "知识补读必须绑定知识库版本");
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
        if (!"PUBLISHED".equals(snapshot.publishStatus())) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR, "快照未发布，不可补读：" + snapshotId);
        }
        if (!knowledgeRepository.isKbVersionMember(kbVersionId, snapshotId)) {
            throw new ConflictException(ErrorCode.VALIDATION_ERROR,
                    "快照不在当前知识库版本：" + kbVersionId);
        }
        List<KnowledgeChunk> chunks = knowledgeRepository.findChunksBySnapshot(snapshotId);
        String articleNo = chunks.stream().filter(c -> c.chunkId().equals(chunkId))
                .findFirst().map(KnowledgeChunk::articleNo).orElse(null);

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
