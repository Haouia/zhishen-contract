package cn.zhishen.contracts.bridge;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

final class BackendClient {
    private static final TypeRef<Map<String, Object>> OBJECT = new TypeRef<>() {};
    private final McpJsonMapper json = McpJsonDefaults.getMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final URI base;
    private final String token;

    BackendClient(String baseUrl, String token) {
        base = URI.create(baseUrl);
        if (!"http".equals(base.getScheme()) || !"127.0.0.1".equals(base.getHost()) ||
                base.getUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null ||
                !"".equals(base.getPath()) && !"/".equals(base.getPath()))
            throw new IllegalArgumentException("MCP_BASE_URL must be a local http://127.0.0.1 origin");
        if (token == null || !token.matches("[A-Za-z0-9_-]{32,64}"))
            throw new IllegalArgumentException("MCP_TOKEN is required");
        this.token = token;
    }

    Map<String, Object> post(String path, Map<String, Object> arguments) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(base.resolve(path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(arguments)))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.body().length() > 2_000_000) throw new IOException("MCP backend response too large");
        Map<String, Object> result = json.readValue(response.body(), OBJECT);
        if (response.statusCode() / 100 != 2) {
            Object error = result.get("error");
            if (error instanceof Map<?, ?> details)
                throw new BackendException(String.valueOf(details.get("code")), String.valueOf(details.get("message")));
            throw new BackendException("MCP_BACKEND_UNAVAILABLE", "本机服务返回错误");
        }
        return result;
    }

    static final class BackendException extends RuntimeException {
        final String code;
        BackendException(String code, String message) { super(message); this.code = code; }
    }
}
