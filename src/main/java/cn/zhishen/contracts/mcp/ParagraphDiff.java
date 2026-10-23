package cn.zhishen.contracts.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 段落级 LCS 差异（移植自 static/app.js compareVersions()，语义一致）：
 * 按段落内容匹配，显示新增与删除；不是文字级修订，也不判断法律含义。不调用模型。
 */
public final class ParagraphDiff {
    private ParagraphDiff() {}
    public record Row(String type, Integer baseParagraphNo, Integer targetParagraphNo, String baseText, String targetText) {}
    public record Result(List<Map<String, Object>> rows, int unchanged, int removed, int added) {}
    public static Result compare(List<String> base, List<String> target) {
        int m = base.size(), n = target.size();
        int[][] dp = new int[m + 1][n + 1];
        for (int i = m - 1; i >= 0; i--)
            for (int j = n - 1; j >= 0; j--)
                dp[i][j] = base.get(i).equals(target.get(j)) ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1]);
        int i = 0, j = 0, removed = 0, added = 0, unchanged = 0;
        List<Row> rows = new ArrayList<>();
        List<Row> left = new ArrayList<>(), right = new ArrayList<>();
        while (i < m || j < n) {
            if (i < m && j < n && base.get(i).equals(target.get(j))) {
                flush(rows, left, right);
                rows.add(new Row("unchanged", i + 1, j + 1, base.get(i), target.get(j)));
                unchanged++; i++; j++;
            } else if (i < m && (j == n || dp[i + 1][j] >= dp[i][j + 1])) {
                left.add(new Row("removed", i + 1, null, base.get(i), ""));
                removed++; i++;
            } else {
                right.add(new Row("added", null, j + 1, "", target.get(j)));
                added++; j++;
            }
        }
        flush(rows, left, right);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Row row : rows) {
            out.add(Map.of("type", row.type(), "base_paragraph_no", row.baseParagraphNo() == null ? "" : row.baseParagraphNo(),
                    "target_paragraph_no", row.targetParagraphNo() == null ? "" : row.targetParagraphNo(),
                    "base_text", row.baseText(), "target_text", row.targetText()));
        }
        return new Result(out, unchanged, removed, added);
    }
    private static void flush(List<Row> rows, List<Row> left, List<Row> right) {
        for (int k = 0; k < Math.max(left.size(), right.size()); k++) {
            if (k < left.size()) rows.add(left.get(k));
            if (k < right.size()) rows.add(right.get(k));
        }
        left.clear(); right.clear();
    }
}
