package cn.zhishen.contracts.drafting;

import cn.zhishen.contracts.ApiException;
import java.util.*;
import java.util.regex.*;

/** 起草事实的金额/日期识别与规范化、单行约束（纯规则，不调用模型）。 */
public final class DraftingValues {
    private DraftingValues() {}

    /** 金额：可选符号前缀 + 数字（含千分位/小数） + 可选"万" + 币种/单位后缀。 */
    public static final Pattern AMOUNT = Pattern.compile("[¥￥]?\\d[\\d,.]*(?:\\.\\d+)?\\s*万?\\s*(?:元|人民币|美元|USD|CNY)");
    /** 日期：2026-03-01 / 2026年3月1日 等。 */
    public static final Pattern DATE = Pattern.compile("\\d{4}[-年/]\\d{1,2}[-月/]\\d{1,2}日?");

    public static List<String> amounts(String s) {
        var result = new ArrayList<String>();
        var m = AMOUNT.matcher(s == null ? "" : s);
        while (m.find()) result.add(m.group());
        return result;
    }

    public static List<String> dates(String s) {
        var result = new ArrayList<String>();
        var m = DATE.matcher(s == null ? "" : s);
        while (m.find()) result.add(m.group());
        return result;
    }

    /** 金额规范化键：去掉分隔符与空白，"80,000 元" → "80000元"；"¥5万" → "5万元"。 */
    public static String amountKey(String amount) {
        String digits = amount.replaceAll("[^0-9]", "");
        String unit = "";
        var m = Pattern.compile("(元|人民币|美元|USD|CNY)").matcher(amount);
        if (m.find()) unit = m.group(1);
        String wan = amount.contains("万") ? "万" : "";
        return digits + wan + unit;
    }

    /** 日期规范化键："2026年3月1日" → "2026-03-01"。 */
    public static String dateKey(String date) {
        var m = Pattern.compile("(\\d{4})[-年/](\\d{1,2})[-月/](\\d{1,2})").matcher(date);
        if (!m.find()) return date;
        return String.format("%s-%02d-%02d", m.group(1), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
    }

    /** 事实值约束：单行、无控制字符/换行、≤max 码点。 */
    public static String singleLine(String value, int max) {
        if (value == null || value.isEmpty()) return "";
        if (value.codePointCount(0, value.length()) > max)
            throw new ApiException(400, "FACT_VALUE_TOO_LONG", "填写内容过长，最多 " + max + " 字");
        if (value.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.LINE_SEPARATOR
                || Character.getType(c) == Character.PARAGRAPH_SEPARATOR))
            throw new ApiException(400, "FACT_VALUE_INVALID", "只能填写单行文字，不支持换行或控制字符");
        String stripped = value.strip();
        for (int i = 0; i < stripped.length(); i++) {
            char c = stripped.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= stripped.length() || !Character.isLowSurrogate(stripped.charAt(++i)))
                    throw new ApiException(400, "FACT_VALUE_INVALID", "非法 Unicode 字符");
            } else if (Character.isLowSurrogate(c)) throw new ApiException(400, "FACT_VALUE_INVALID", "非法 Unicode 字符");
        }
        return stripped;
    }

    public static final Set<String> SKIP_WORDS = Set.of("跳过", "待定", "不知道", "不清楚", "暂无", "没有", "skip");
}
