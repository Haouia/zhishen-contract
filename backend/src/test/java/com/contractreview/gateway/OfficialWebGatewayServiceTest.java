package com.contractreview.gateway;

import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.KnowledgeRepository;
import com.contractreview.persistence.KnowledgeRepository.OfficialSource;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.SupplementRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OfficialWebGatewayServiceTest {

    private final KnowledgeRepository sources = mock(KnowledgeRepository.class);
    private final SupplementRepository attempts = mock(SupplementRepository.class);
    private HttpServer server;
    private OfficialWebGatewayService gateway;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        reply("/unavailable", 503, "unavailable");
        reply("/empty", 200, "<p>no results</p>");
        reply("/search", 200, "<a href='/article'>测试条目</a>");
        server.start();
        RunRepository runs = mock(RunRepository.class);
        when(runs.tryIncrementWebSearch("run")).thenReturn(true);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        gateway = new OfficialWebGatewayService(true, Duration.ofSeconds(3), 20_000, "test",
                runs, mock(ExternalCallRepository.class), attempts, sources, new RequestFingerprint(), transactions);
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void 全部来源失败时无命中并记录FAILED() {
        Map<String, Object> result = search(source("failed", "/unavailable"));
        assertThat(result).containsEntry("hits", List.of())
                .containsEntry("sourceErrors", Map.of("failed", "OFFICIAL_WEB_UNREACHABLE"));
        assertThat(((Map<?, ?>) result.get("supplement")).get("status")).isEqualTo("FAILED");
        verify(attempts).finish(anyString(), eq("FAILED"), isNull(), contains("failed"));
    }

    @Test
    void 来源可用但未命中时记录INSUFFICIENT() {
        assertThat(search(source("empty", "/empty"))).containsEntry("hits", List.of());
        verify(attempts).finish(anyString(), eq("INSUFFICIENT"), contains("0 条命中"), isNull());
    }

    @Test
    void 部分来源失败时只统计实际链接() {
        Map<String, Object> result = search(source("failed", "/unavailable"), source("working", "/search"));
        assertThat((List<?>) result.get("hits")).hasSize(1);
        assertThat(result).containsEntry("sourceErrors", Map.of("failed", "OFFICIAL_WEB_UNREACHABLE"));
        verify(attempts).finish(anyString(), eq("SUCCEEDED"), contains("1 条命中"), isNull());
    }

    private Map<String, Object> search(OfficialSource... enabled) {
        when(sources.findEnabledOfficialSources()).thenReturn(List.of(enabled));
        return gateway.searchOfficialSources("run", Map.of("query", "test"));
    }

    private OfficialSource source(String code, String path) {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        return new OfficialSource(code, code, code, "127.0.0.1", base, null, base + path + "?q={query}", null);
    }

    private void reply(String path, int status, String html) {
        server.createContext(path, exchange -> {
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (var out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
    }
}
