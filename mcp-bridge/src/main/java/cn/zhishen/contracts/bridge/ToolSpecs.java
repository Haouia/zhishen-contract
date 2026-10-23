package cn.zhishen.contracts.bridge;

import io.modelcontextprotocol.spec.McpSchema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ToolSpecs {
    private ToolSpecs() {}

    static List<McpSchema.Tool> all() {
        return List.of(
                tool("search_contracts", "检索当前授权范围内的合同元数据", fields(
                        "query", string(80), "project_id", integer(), "category", string(24), "status", string(24),
                        "page", integer(), "page_size", integer(), "sort", string(20), "direction", string(4)), List.of()),
                tool("read_contract_version", "分段读取授权合同的指定版本正文", fields(
                        "contract_id", integer(), "version_id", integer(), "version_no", integer(),
                        "offset_paragraph", integer(), "limit", integer()), List.of("contract_id")),
                tool("get_review_result", "读取已保存的审查报告及真实来源", fields(
                        "contract_id", integer(), "version_id", integer(), "report_id", integer()), List.of()),
                tool("list_review_tasks", "列出当前可访问的人工复核任务", fields(
                        "contract_id", integer(), "status", string(24), "page", integer(), "page_size", integer()), List.of()),
                tool("compare_versions", "按段落比较两个已保存版本", fields(
                        "contract_id", integer(), "base_version_id", integer(), "base_version_no", integer(),
                        "target_version_id", integer(), "target_version_no", integer()), List.of("contract_id")),
                tool("read_legal_source", "读取已保存法规快照；不联网核验现行效力", fields(
                        "source_id", integer(), "article_no", string(32), "offset", integer(), "limit", integer()), List.of("source_id"))
        );
    }

    private static McpSchema.Tool tool(String name, String description, Map<String, Object> properties, List<String> required) {
        return McpSchema.Tool.builder(name, Map.of("type", "object", "properties", properties,
                        "required", required, "additionalProperties", false))
                .description(description)
                .annotations(McpSchema.ToolAnnotations.builder().readOnlyHint(true).destructiveHint(false).openWorldHint(false).build())
                .build();
    }

    private static Map<String, Object> fields(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    private static Map<String, Object> string(int max) { return Map.of("type", "string", "maxLength", max); }
    private static Map<String, Object> integer() { return Map.of("type", "integer", "minimum", 1); }
}
