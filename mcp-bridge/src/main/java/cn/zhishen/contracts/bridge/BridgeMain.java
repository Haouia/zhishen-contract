package cn.zhishen.contracts.bridge;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

public final class BridgeMain {
    private BridgeMain() {}

    public static void main(String[] args) throws InterruptedException {
        try {
            var backend = new BackendClient(System.getenv().getOrDefault("MCP_BASE_URL", "http://127.0.0.1:8086"),
                    System.getenv("MCP_TOKEN"));
            var eof = new CountDownLatch(1);
            InputStream input = new FilterInputStream(System.in) {
                @Override public int read() throws IOException { return end(super.read()); }
                @Override public int read(byte[] bytes, int off, int len) throws IOException { return end(super.read(bytes, off, len)); }
                private int end(int value) { if (value == -1) eof.countDown(); return value; }
            };
            var transport = new StdioServerTransportProvider(McpJsonDefaults.getMapper(), input, System.out, 65536);
            var builder = McpServer.sync(transport).serverInfo("zhishen-contracts", "1.0.0")
                    .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build());
            for (var tool : ToolSpecs.all())
                builder.toolCall(tool, (exchange, request) -> call(backend, tool.name(), request.arguments()));
            var server = builder.build();
            try { eof.await(); } finally { server.close(); }
        } catch (RuntimeException e) {
            System.err.println("MCP bridge could not start: " + e.getMessage());
            System.exit(1);
        }
    }

    private static McpSchema.CallToolResult call(BackendClient backend, String name, Map<String, Object> arguments) {
        Map<String, Object> input = arguments == null ? Map.of() : arguments;
        try {
            String path = switch (name) {
                case "search_contracts" -> "/api/integrations/mcp/search/contracts";
                case "read_contract_version" -> "/api/integrations/mcp/contracts/" + id(input, "contract_id")
                        + (input.get("version_id") == null ? "/versions/paragraphs"
                        : "/versions/" + id(input, "version_id") + "/paragraphs");
                case "get_review_result" -> "/api/integrations/mcp/reports/locate";
                case "list_review_tasks" -> "/api/integrations/mcp/tasks";
                case "compare_versions" -> "/api/integrations/mcp/contracts/" + id(input, "contract_id") + "/compare";
                case "read_legal_source" -> "/api/integrations/mcp/legal-sources/locate";
                default -> throw new BackendClient.BackendException("INVALID_REQUEST", "未知工具");
            };
            Map<String, Object> result = backend.post(path, input);
            return McpSchema.CallToolResult.builder().textContent(List.of(String.valueOf(result.get("text"))))
                    .structuredContent(result).build();
        } catch (BackendClient.BackendException e) {
            return error(e.code, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error("INVALID_REQUEST", "请输入有效的对象编号");
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return error("MCP_BACKEND_UNAVAILABLE", "本机服务不可用或响应超时");
        }
    }

    private static long id(Map<String, Object> input, String key) {
        long value = Long.parseLong(String.valueOf(input.get(key)));
        if (value < 1) throw new IllegalArgumentException();
        return value;
    }

    private static McpSchema.CallToolResult error(String code, String message) {
        Map<String, Object> details = Map.of("code", code, "message", message);
        return McpSchema.CallToolResult.builder().textContent(List.of(code + "：" + message))
                .structuredContent(details).isError(true).build();
    }
}
