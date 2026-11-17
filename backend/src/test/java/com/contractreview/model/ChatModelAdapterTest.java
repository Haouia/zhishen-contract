package com.contractreview.model;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.gateway.UncertainSendException;
import com.contractreview.persistence.ConfigRepository.ModelProfile;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ChatModelAdapter} 超时语义（审计 D7 接线验证）。
 *
 * <p>读超时意味着请求可能已送达、响应丢失：必须抛 {@link UncertainSendException}
 * 交给网关转 UNCERTAIN → PENDING，绝不能当成普通失败自动重发（重复计费）。</p>
 */
class ChatModelAdapterTest {

    private static final ModelProfile PROFILE =
            new ModelProfile("p1", "deepseek-chat", "deepseek", "deepseek-chat", "REAL", true);

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private ChatModelAdapter adapter(String baseUrl, Duration readTimeout) {
        return new ChatModelAdapter("test-key", baseUrl, "deepseek-chat", 1.0, 2.0,
                128_000, Duration.ofSeconds(2), readTimeout);
    }

    private HttpServer start(int status, String body, long delayMillis) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            try {
                if (delayMillis > 0) {
                    Thread.sleep(delayMillis);
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        return server;
    }

    @Test
    void 读超时抛UncertainSendException而非普通失败() throws IOException {
        HttpServer s = start(200, "{}", 1500);
        ChatModelAdapter adapter = adapter("http://127.0.0.1:" + s.getAddress().getPort(),
                Duration.ofMillis(200));

        assertThatThrownBy(() -> adapter.call(PROFILE, List.of(), List.of()))
                .isInstanceOf(UncertainSendException.class)
                .hasMessageContaining("禁止自动重发");
    }

    @Test
    void 服务端错误响应抛MODEL_ERROR且不重发() throws IOException {
        HttpServer s = start(500, "{\"error\":{\"message\":\"boom\"}}", 0);
        ChatModelAdapter adapter = adapter("http://127.0.0.1:" + s.getAddress().getPort(),
                Duration.ofSeconds(2));

        assertThatThrownBy(() -> adapter.call(PROFILE, List.of(), List.of()))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode())
                        .isEqualTo(ErrorCode.MODEL_ERROR))
                .hasMessageContaining("boom");
    }

    @Test
    void 正常响应解析消息与用量() throws IOException {
        String body = """
                {"choices":[{"message":{"role":"assistant","content":"好的","tool_calls":[
                  {"id":"c1","type":"function","function":{"name":"read_contract_blocks","arguments":"{}"}}]}}],
                 "usage":{"prompt_tokens":100,"completion_tokens":50}}
                """;
        HttpServer s = start(200, body, 0);
        ChatModelAdapter adapter = adapter("http://127.0.0.1:" + s.getAddress().getPort(),
                Duration.ofSeconds(2));

        Map<String, Object> result = adapter.call(PROFILE, List.of(), List.of());

        assertThat(result.get("model")).isEqualTo("deepseek-chat");
        @SuppressWarnings("unchecked")
        Map<String, Object> message = (Map<String, Object>) result.get("message");
        assertThat(message.get("content")).isEqualTo("好的");
        assertThat((List<?>) message.get("tool_calls")).hasSize(1);

        @SuppressWarnings("unchecked")
        Map<String, Object> usage = (Map<String, Object>) result.get("usage");
        assertThat(usage.get("input_tokens")).isEqualTo(100);
        assertThat(usage.get("output_tokens")).isEqualTo(50);
        // 单价 1 元/百万输入 + 2 元/百万输出：100*1 + 50*2 = 200 微
        assertThat(usage.get("cost_known")).isEqualTo(true);
        assertThat(usage.get("cost_micro")).isEqualTo(200L);
        assertThat(adapter.maximumCostMicro()).isEqualTo(256_000L);
    }

    @Test
    void 返回成功但缺少用量时保留预留待核对() throws IOException {
        HttpServer s = start(200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}", 0);
        ChatModelAdapter adapter = adapter("http://127.0.0.1:" + s.getAddress().getPort(),
                Duration.ofSeconds(2));
        assertThatThrownBy(() -> adapter.call(PROFILE, List.of(), List.of()))
                .isInstanceOf(UncertainSendException.class)
                .hasMessageContaining("费用待核对");
    }
}
