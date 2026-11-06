package com.contractreview.common;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code extraction_warnings} JSON 数组解析。
 *
 * <p>契约层三处（合同详情、内部网关 context、工具网关 document）原先各自实现；
 * 统一在此解析，损坏数据降级为空列表（不阻断主流程）。</p>
 */
public final class WarningsJson {

    private WarningsJson() {}

    /** @return 警告列表；null/空白或非法 JSON 返回空列表 */
    public static List<String> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = Json.MAPPER.readTree(raw);
            List<String> warnings = new ArrayList<>();
            for (JsonNode w : node) {
                warnings.add(w.asText());
            }
            return warnings;
        } catch (JacksonException e) {
            return List.of();
        }
    }
}
