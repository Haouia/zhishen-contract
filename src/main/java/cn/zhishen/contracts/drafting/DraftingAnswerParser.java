package cn.zhishen.contracts.drafting;

import cn.zhishen.contracts.ApiException;
import java.util.*;

/**
 * 离线 Mock 回答解析器（纯规则，绝不调用模型）：
 * 从用户自由文本中提取当前询问事实的值，并把识别到的金额/日期归入对应 AMOUNT/DATE 事实，
 * 保证「新增金额、日期或交易安排必须出现在可确认清单中」。
 */
public final class DraftingAnswerParser {
    private DraftingAnswerParser() {}

    /** 解析结果：fills=需要写入清单的 {fact_key → 值}；skip=明确跳过当前问题；resolvedConflict=澄清命中。 */
    public record Parse(Map<String, String> fills, boolean skip, boolean resolvedConflict, List<String> extraNotes) {}

    public Parse parse(DraftingTypes.Type type, List<Map<String, Object>> facts, String raw) {
        String content = DraftingValues.singleLine(raw, 500);
        if (content.isEmpty()) throw new ApiException(400, "ANSWER_EMPTY", "请填写回答内容");
        var fills = new LinkedHashMap<String, String>();
        var notes = new ArrayList<String>();
        Map<String, Map<String, Object>> byKey = new HashMap<>();
        for (var f : facts) byKey.put(String.valueOf(f.get("fact_key")), f);

        // 1) 待处理事实：优先冲突澄清，其次第一个 missing
        Map<String, Object> pending = null;
        for (var f : facts) {
            if ("conflict".equals(f.get("status"))) { pending = f; break; }
        }
        if (pending == null) {
            for (var f : facts) if ("missing".equals(f.get("status"))) { pending = f; break; }
        }

        boolean skip = false;
        if (pending != null && "conflict".equals(pending.get("status"))) {
            // 澄清：candidates = [旧值(note), 新值(value)]
            String old = String.valueOf(pending.getOrDefault("note", ""));
            String next = String.valueOf(pending.getOrDefault("value", ""));
            String chosen = matchCandidate(content, old, next);
            if (chosen != null) {
                fills.put(String.valueOf(pending.get("fact_key")), chosen);
                return new Parse(fills, false, true, notes);
            }
            return new Parse(fills, false, false, notes); // 仍未澄清，等待更明确回答
        }

        if (pending != null && DraftingValues.SKIP_WORDS.contains(content.toLowerCase(Locale.ROOT))) {
            return new Parse(fills, true, false, notes);
        }

        // 2) 当前询问事实直接取整句
        if (pending != null) fills.put(String.valueOf(pending.get("fact_key")), content);

        // 3) 识别金额/日期，归位到该类型尚未填写的 AMOUNT/DATE 事实（不静默丢弃）
        List<String> amounts = DraftingValues.amounts(content);
        List<String> dates = DraftingValues.dates(content);
        for (var fact : type.facts()) {
            var row = byKey.get(fact.key());
            if (row == null || !"missing".equals(row.get("status"))) continue;
            if (fact.kind().equals("AMOUNT") && !amounts.isEmpty() && !fills.containsKey(fact.key())) {
                fills.put(fact.key(), amounts.getFirst());
                notes.add(fact.label() + "（从对话中识别）");
            } else if (fact.kind().equals("DATE") && !dates.isEmpty() && !fills.containsKey(fact.key())) {
                fills.put(fact.key(), dates.getFirst());
                notes.add(fact.label() + "（从对话中识别）");
            }
        }
        return new Parse(fills, false, false, notes);
    }

    private String matchCandidate(String content, String a, String b) {
        for (String candidate : List.of(a, b)) {
            if (!candidate.isBlank() && candidate.codePointCount(0, candidate.length()) >= 2
                    && (content.contains(candidate) || candidate.contains(content))) return candidate;
        }
        return null;
    }
}
