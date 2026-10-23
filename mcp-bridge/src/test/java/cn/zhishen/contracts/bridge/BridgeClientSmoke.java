package cn.zhishen.contracts.bridge;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 本机替身客户端：默认仅测试断连；MCP_LIVE_SMOKE=true 时使用隔离 Demo 后端。 */
public final class BridgeClientSmoke {
    private BridgeClientSmoke() {}

    public static void main(String[] args) {
        if (args.length != 2) throw new IllegalArgumentException("Usage: BridgeClientSmoke <java> <bridge-jar>");
        boolean live = "true".equals(System.getenv("MCP_LIVE_SMOKE"));
        var server = ServerParameters.builder(args[0]).args("-jar", args[1])
                .addEnvVar("MCP_TOKEN", live ? System.getenv("MCP_TOKEN") : "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
                .addEnvVar("MCP_BASE_URL", live ? System.getenv("MCP_BASE_URL") : "http://127.0.0.1:19999").build();
        var transport = new StdioClientTransport(server, McpJsonDefaults.getMapper());
        try (var client = McpClient.sync(transport).initializationTimeout(Duration.ofSeconds(10))
                .requestTimeout(Duration.ofSeconds(12)).build()) {
            client.initialize();
            Set<String> names = client.listTools().tools().stream().map(McpSchema.Tool::name).collect(Collectors.toSet());
            if (!names.equals(Set.of("search_contracts", "read_contract_version", "get_review_result",
                    "list_review_tasks", "compare_versions", "read_legal_source")))
                throw new AssertionError("Unexpected tool list: " + names);
            if (live) {
                var search = client.callTool(new McpSchema.CallToolRequest("search_contracts", Map.of()));
                if (Boolean.TRUE.equals(search.isError())) throw new AssertionError("Search failed: " + search.structuredContent());
                var rows = (java.util.List<?>) ((Map<?, ?>) search.structuredContent()).get("items");
                var contract = rows.stream().map(item -> (Map<?, ?>) item)
                        .filter(item -> item.get("latest_version_no") instanceof Number n && n.longValue() == 2)
                        .findFirst().orElseThrow(() -> new AssertionError("Demo two-version contract missing"));
                long id = ((Number) contract.get("contract_id")).longValue();
                for (var request : java.util.List.of(
                        new McpSchema.CallToolRequest("read_contract_version", Map.of("contract_id", id, "version_no", 1)),
                        new McpSchema.CallToolRequest("get_review_result", Map.of("contract_id", id)),
                        new McpSchema.CallToolRequest("list_review_tasks", Map.of()),
                        new McpSchema.CallToolRequest("compare_versions", Map.of("contract_id", id, "base_version_no", 1, "target_version_no", 2)))) {
                    var result = client.callTool(request);
                    if (Boolean.TRUE.equals(result.isError())) throw new AssertionError(request.name() + " failed: " + result.structuredContent());
                }
                var legal = client.callTool(new McpSchema.CallToolRequest("read_legal_source", Map.of("source_id", 1)));
                if (!Boolean.TRUE.equals(legal.isError()) || !"MCP_LEGAL_UNAVAILABLE".equals(((Map<?, ?>) legal.structuredContent()).get("code")))
                    throw new AssertionError("Legal snapshot fallback changed: " + legal.structuredContent());
                System.out.println("SDK_LIVE_OK tools=6 demo_success=5 legal_unavailable=1");
                return;
            }
            for (String name : names) {
                Map<String, Object> input = switch (name) {
                    case "read_contract_version" -> Map.of("contract_id", 1, "version_id", 1);
                    case "compare_versions" -> Map.of("contract_id", 1, "base_version_id", 1, "target_version_id", 2);
                    case "read_legal_source" -> Map.of("source_id", 1);
                    case "get_review_result" -> Map.of("contract_id", 1);
                    default -> Map.of();
                };
                var result = client.callTool(new McpSchema.CallToolRequest(name, input));
                var details = (Map<?, ?>) result.structuredContent();
                if (!Boolean.TRUE.equals(result.isError()) || !"MCP_BACKEND_UNAVAILABLE".equals(details.get("code")))
                    throw new AssertionError(name + " did not report disconnected backend: " + details);
            }
            System.out.println("SDK_CLIENT_OK tools=" + names.size() + " disconnected_calls=" + names.size());
        }
        transport.awaitForExit();
    }
}
