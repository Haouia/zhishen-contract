package com.contractreview.service;

import com.contractreview.persistence.ContractRepository.ContractBlock;
import com.contractreview.persistence.ResultRepository.Revision;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 修改候选冲突矩阵（T4.3）。
 *
 * <p>规则（需求 §4.1/EXR-010）：同锚点 ≤1 个 replace；replace 与该锚点任何插入冲突；
 * 同方向插入 ≤1；同锚点允许 1 个 insert_before 与 1 个 insert_after 共存。任一冲突整体拒绝。</p>
 *
 * <p>应用顺序按原合同块顺序：逐块先 insert_before，再输出替换文本或原块，最后 insert_after；
 * 文首插入用首块 insert_before、文末插入用末块 insert_after。</p>
 */
@Component
public class ConflictResolver {

    /** 应用后的新块（inserted 标记是否为新插入块；inserted 块 blockId 由候选 id 派生）。 */
    public record AppliedBlock(String blockId, String text, boolean inserted) {}

    /**
     * 校验冲突，返回冲突描述列表（空 = 无冲突）。
     *
     * @param accepted 待应用的候选（已通过有效性复核的 PROPOSED 候选）
     */
    public List<String> validate(List<Revision> accepted) {
        List<String> conflicts = new ArrayList<>();
        Map<String, List<Revision>> byAnchor = new LinkedHashMap<>();
        for (Revision r : accepted) {
            byAnchor.computeIfAbsent(r.anchorBlockId(), k -> new ArrayList<>()).add(r);
        }
        for (Map.Entry<String, List<Revision>> e : byAnchor.entrySet()) {
            List<Revision> revs = e.getValue();
            long replaces = revs.stream().filter(r -> "REPLACE".equals(r.operation())).count();
            long before = revs.stream().filter(r -> "INSERT_BEFORE".equals(r.operation())).count();
            long after = revs.stream().filter(r -> "INSERT_AFTER".equals(r.operation())).count();
            if (replaces > 1) {
                conflicts.add("锚点 " + e.getKey() + " 存在多个 replace，冲突");
            }
            if (replaces > 0 && (before > 0 || after > 0)) {
                conflicts.add("锚点 " + e.getKey() + " 的 replace 与插入共存，冲突");
            }
            if (before > 1) {
                conflicts.add("锚点 " + e.getKey() + " 存在多个 insert_before，冲突");
            }
            if (after > 1) {
                conflicts.add("锚点 " + e.getKey() + " 存在多个 insert_after，冲突");
            }
        }
        return conflicts;
    }

    /**
     * 按块序应用候选，生成新正文块序列。
     *
     * @param accepted 已通过冲突校验的候选
     * @param blocks   原版本块（按 seq_no 升序）
     */
    public List<AppliedBlock> apply(List<Revision> accepted, List<ContractBlock> blocks) {
        Map<String, Revision> replaceByAnchor = new LinkedHashMap<>();
        Map<String, Revision> beforeByAnchor = new LinkedHashMap<>();
        Map<String, Revision> afterByAnchor = new LinkedHashMap<>();
        for (Revision r : accepted) {
            switch (r.operation()) {
                case "REPLACE" -> replaceByAnchor.put(r.anchorBlockId(), r);
                case "INSERT_BEFORE" -> beforeByAnchor.put(r.anchorBlockId(), r);
                case "INSERT_AFTER" -> afterByAnchor.put(r.anchorBlockId(), r);
                default -> { /* 未知操作已在有效性复核拒绝 */ }
            }
        }

        List<AppliedBlock> result = new ArrayList<>();
        for (ContractBlock b : blocks) {
            Revision before = beforeByAnchor.get(b.blockId());
            if (before != null) {
                result.add(new AppliedBlock(insertedBlockId(before, "b"), before.replacementText(), true));
            }
            Revision replace = replaceByAnchor.get(b.blockId());
            if (replace != null) {
                result.add(new AppliedBlock(b.blockId(), replace.replacementText(), false));
            } else {
                result.add(new AppliedBlock(b.blockId(), b.text(), false));
            }
            Revision after = afterByAnchor.get(b.blockId());
            if (after != null) {
                result.add(new AppliedBlock(insertedBlockId(after, "a"), after.replacementText(), true));
            }
        }
        return result;
    }

    /** 插入块 id 派生：前缀 + 候选 id（候选 id 1-40 字符，加前缀仍 <64）。 */
    private static String insertedBlockId(Revision r, String prefix) {
        return prefix + "-" + r.candidateId();
    }
}
