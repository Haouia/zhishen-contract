package com.contractreview.mcp;

import com.contractreview.agent.AgentStateMachine;
import com.contractreview.gateway.RequestFingerprint;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.ExternalCallRepository.ExternalCall;
import com.contractreview.persistence.LegalReferenceRepository;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.SupplementRepository;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 法律 MCP 网关测试（审计 C4）。
 *
 * <p>用 Mockito 替换 {@link McpSyncClient}（注入私有 client 字段），不建真实连接：
 * 覆盖白名单、字段映射、structuredContent 优先、schema 漂移、限流/超时分类、
 * 超时不重发转 UNCERTAIN、条文不存在空结果。</p>
 */
class McpGatewayServiceTest {

    private static final String RUN = "run-1";

    private RunRepository runRepository;
    private ExternalCallRepository externalCallRepository;
    private LegalReferenceRepository legalReferenceRepository;
    private SupplementRepository supplementRepository;
    private RequestFingerprint fingerprint;
    private AgentStateMachine stateMachine;
    private McpSyncClient client;
    private McpGatewayService service;

    @BeforeEach
    void setUp() {
        runRepository = mock(RunRepository.class);
        externalCallRepository = mock(ExternalCallRepository.class);
        legalReferenceRepository = mock(LegalReferenceRepository.class);
        supplementRepository = mock(SupplementRepository.class);
        fingerprint = mock(RequestFingerprint.class);
        stateMachine = mock(AgentStateMachine.class);
        client = mock(McpSyncClient.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());

        when(fingerprint.fingerprint(any())).thenReturn("req-sha");
        when(fingerprint.canonicalize(any())).thenReturn("{}");
        when(fingerprint.sha256Hex(anyString())).thenReturn("sha");
        when(runRepository.tryIncrementMcpSearch(RUN)).thenReturn(true);
        when(runRepository.tryIncrementMcpFetch(RUN)).thenReturn(true);
        when(supplementRepository.nextAttemptNo(RUN, "LEGAL_MCP")).thenReturn(1);
        when(externalCallRepository.nextStepNo(RUN)).thenReturn(1);
        when(externalCallRepository.insertReserved(anyString(), anyInt(), anyString(),
                anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(7L);
        when(client.listTools()).thenReturn(new McpSchema.ListToolsResult(
                List.of(McpSchema.Tool.builder("search_law_articles").build()), null));

        service = new McpGatewayService(true, "http://127.0.0.1:8200", "/mcp", "token",
                Duration.ofSeconds(5), Duration.ofMinutes(5), "search_law_articles",
                runRepository, externalCallRepository, legalReferenceRepository,
                supplementRepository, fingerprint, stateMachine, txManager);
        ReflectionTestUtils.setField(service, "client", client);
    }

    private static McpSchema.CallToolResult structured(Object payload) {
        return McpSchema.CallToolResult.builder().content(List.of())
                .structuredContent(payload).build();
    }

    private static McpSchema.CallToolResult textResult(String text, boolean isError) {
        return McpSchema.CallToolResult.builder()
                .content(List.of(new McpSchema.TextContent(text)))
                .isError(isError).build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> supplement(Map<String, Object> result) {
        return (Map<String, Object>) result.get("supplement");
    }

    @Test
    void 未启用时返回降级结果且不建连() {
        McpGatewayService disabled = new McpGatewayService(false, "http://127.0.0.1:8200", "/mcp",
                "", Duration.ofSeconds(5), Duration.ofMinutes(5), "search_law_articles",
                runRepository, externalCallRepository, legalReferenceRepository,
                supplementRepository, fingerprint, stateMachine, mock(PlatformTransactionManager.class));

        Map<String, Object> result = disabled.searchLegalReferences(RUN, Map.of("query", "付款"));

        assertThat(result.get("results")).isEqualTo(List.of());
        assertThat(supplement(result).get("status")).isEqualTo("DISABLED");
        verify(client, never()).callTool(any());
    }

    @Test
    void 白名单外工具直接拒绝且不建连() {
        McpGatewayService restricted = new McpGatewayService(true, "http://127.0.0.1:8200", "/mcp",
                "", Duration.ofSeconds(5), Duration.ofMinutes(5), "other_tool",
                runRepository, externalCallRepository, legalReferenceRepository,
                supplementRepository, fingerprint, stateMachine, mock(PlatformTransactionManager.class));
        ReflectionTestUtils.setField(restricted, "client", client);

        Map<String, Object> result = restricted.searchLegalReferences(RUN, Map.of("query", "付款"));

        assertThat(supplement(result).get("status")).isEqualTo("FAILED");
        assertThat(supplement(result).get("errorCode")).isEqualTo("TOOL_DISABLED");
        verify(client, never()).callTool(any());
    }

    @Test
    void 检索命中按远端字段映射并记预算一次() {
        when(client.callTool(any())).thenReturn(structured(Map.of("result", List.of(
                Map.of("gid", "g1", "law_title", "示例合同法", "article_label", "第一条",
                        "timeliness", "IN_FORCE", "article_content", "甲方应付款。"),
                Map.of("gid", "g2", "law_title", "示例合同法", "article_label", "第二条",
                        "timeliness", "UNKNOWN", "article_content", "乙方应交付。")))));

        Map<String, Object> result = service.searchLegalReferences(RUN, Map.of("query", "付款"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hits = (List<Map<String, Object>>) result.get("results");
        assertThat(hits).hasSize(2);
        assertThat(hits.get(0))
                .containsEntry("refId", "g1")
                .containsEntry("title", "示例合同法")
                .containsEntry("articleNo", "第一条")
                .containsEntry("effectStatus", "IN_FORCE")
                .containsEntry("snippet", "甲方应付款。");
        assertThat(supplement(result).get("status")).isEqualTo("SUCCEEDED");
        verify(runRepository).tryIncrementMcpSearch(RUN);
        verify(supplementRepository).finish(anyString(), eq("SUCCEEDED"), contains("2 条"), isNull());
    }

    @Test
    void 恢复审查议题复用实际返回资料() {
        ExternalCall previous = mock(ExternalCall.class);
        String payload = """
                {"result":[{"gid":"test-ref","law_title":"测试法规","article_label":"第一条",
                  "article_content":"测试资料正文。","citation":"https://example.test/law"}]}
                """;
        when(previous.sendState()).thenReturn("DONE");
        when(previous.responsePayload()).thenReturn(payload);
        when(runRepository.lockRunningReview(RUN)).thenReturn(true);
        when(externalCallRepository.findLegalSearch(RUN, "req-sha")).thenReturn(Optional.empty(), Optional.of(previous));
        when(client.callTool(any())).thenReturn(textResult(payload, false));

        var first = service.searchReviewTopic(RUN, "价款");
        assertThat(supplement(first).get("status")).isEqualTo("SUCCEEDED");
        assertThat(first.get("results").toString()).contains("https://example.test/law", "测试资料正文。");
        assertThat(service.searchReviewTopic(RUN, "价款")).isEqualTo(first);
        verify(runRepository).tryIncrementMcpSearch(RUN);
        verify(client).callTool(argThat(req -> req.arguments().equals(Map.of("query_text", "价款"))));
    }

    @Test
    void 结构化内容优先于文本() {
        when(client.callTool(any())).thenReturn(McpSchema.CallToolResult.builder()
                .content(List.of(new McpSchema.TextContent("这不是 JSON")))
                .structuredContent(Map.of("result", List.of(Map.of("gid", "g1"))))
                .build());

        Map<String, Object> result = service.searchLegalReferences(RUN, Map.of("query", "x"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hits = (List<Map<String, Object>>) result.get("results");
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).get("refId")).isEqualTo("g1");
    }

    @Test
    void 响应缺result字段按schema漂移失败() {
        when(client.callTool(any())).thenReturn(structured(Map.of("unexpected", "shape")));

        Map<String, Object> result = service.searchLegalReferences(RUN, Map.of("query", "x"));

        assertThat(supplement(result).get("status")).isEqualTo("FAILED");
        assertThat(supplement(result).get("errorCode")).isEqualTo("MCP_SCHEMA_CHANGED");
    }

    @Test
    void 非JSON文本按schema漂移失败() {
        when(client.callTool(any())).thenReturn(textResult("plain text", false));

        Map<String, Object> result = service.searchLegalReferences(RUN, Map.of("query", "x"));

        assertThat(supplement(result).get("errorCode")).isEqualTo("MCP_SCHEMA_CHANGED");
    }

    @Test
    void 限流错误映射为MCP_RATE_LIMIT() {
        when(client.callTool(any())).thenReturn(textResult("429 Too Many Requests", true));

        Map<String, Object> result = service.searchLegalReferences(RUN, Map.of("query", "x"));

        assertThat(supplement(result).get("status")).isEqualTo("FAILED");
        assertThat(supplement(result).get("errorCode")).isEqualTo("MCP_RATE_LIMIT");
        verify(supplementRepository).finish(anyString(), eq("FAILED"), isNull(), contains("MCP_RATE_LIMIT"));
    }

    @Test
    void 条文不存在按正常空结果处理() {
        when(client.callTool(any())).thenReturn(textResult("not found", true));

        Map<String, Object> result = service.searchLegalReferences(RUN, Map.of("query", "x"));

        assertThat(supplement(result).get("status")).isEqualTo("SUCCEEDED");
        assertThat(result.get("results")).isEqualTo(List.of());
        verify(supplementRepository).finish(anyString(), eq("SUCCEEDED"), anyString(), isNull());
    }

    @Test
    void 远端超时转UNCERTAIN且只调用一次() {
        when(client.callTool(any())).thenThrow(
                new RuntimeException("timed out", new TimeoutException("read timed out")));

        Map<String, Object> result = service.searchLegalReferences(RUN, Map.of("query", "x"));

        assertThat(supplement(result).get("status")).isEqualTo("UNCERTAIN");
        assertThat(supplement(result).get("errorCode")).isEqualTo("MCP_TIMEOUT");
        verify(client, times(1)).callTool(any());
        verify(externalCallRepository).markUncertain(eq(7L), eq("MCP_TIMEOUT"), anyString());
        verify(stateMachine).transition(RUN, AgentStateMachine.RunStatus.RUNNING,
                AgentStateMachine.RunStatus.PENDING, "MCP 调用发送结果不明，需人工核对");
    }

    @Test
    void 搜索次数超限返回SKIPPED且不建连() {
        when(runRepository.tryIncrementMcpSearch(RUN)).thenReturn(false);

        Map<String, Object> result = service.searchLegalReferences(RUN, Map.of("query", "x"));

        assertThat(supplement(result).get("status")).isEqualTo("SKIPPED");
        assertThat(supplement(result).get("errorCode")).isEqualTo("LIMIT_EXCEEDED");
        verify(client, never()).callTool(any());
    }

    @Test
    void 读取条文缺少ref_id直接失败() {
        Map<String, Object> result = service.getLegalReference(RUN, Map.of());

        assertThat(supplement(result).get("status")).isEqualTo("FAILED");
        assertThat(supplement(result).get("errorCode")).isEqualTo("MCP_UNAVAILABLE");
        verify(client, never()).callTool(any());
    }

    @Test
    void 读取条文结构化为legal_reference并落库() {
        when(client.callTool(any())).thenReturn(structured(Map.of("result", List.of(
                Map.of("gid", "g9", "law_title", "示例法", "article_label", "第三条",
                        "article_content", "应当依法履行。", "timeliness", "IN_FORCE",
                        "citation", "https://example.gov.cn/law", "issue_date", "2020-01-02",
                        "implementation_date", "2020-03-01", "issue_department", "示例部")))));

        Map<String, Object> result = service.getLegalReference(RUN, Map.of("ref_id", "g9"));

        assertThat(result)
                .containsEntry("refId", "g9")
                .containsEntry("title", "示例法")
                .containsEntry("articleNo", "第三条")
                .containsEntry("effectStatus", "IN_FORCE")
                .containsEntry("provider", "PKULAW_MCP")
                .containsEntry("verificationStatus", "UNVERIFIED")
                .containsEntry("content", "应当依法履行。");
        verify(runRepository).tryIncrementMcpFetch(RUN);
        verify(legalReferenceRepository).insert(anyString(), eq("PKULAW_MCP"), eq("g9"),
                eq("示例法"), eq("第三条"), any(), any(), any(), eq("IN_FORCE"),
                eq("https://example.gov.cn/law"), eq("https://example.gov.cn/law"),
                eq("应当依法履行。"), anyString(), eq(7L), anyString());
        verify(externalCallRepository).markDone(eq(7L), anyString(), anyString(), anyString(),
                any(), any(), anyString(), anyBoolean(), any(), any());
    }

    @Test
    void 读取条文正文为空按无内容失败() {
        when(client.callTool(any())).thenReturn(structured(Map.of("result", List.of(
                Map.of("gid", "g9", "law_title", "示例法")))));

        Map<String, Object> result = service.getLegalReference(RUN, Map.of("ref_id", "g9"));

        assertThat(supplement(result).get("status")).isEqualTo("FAILED");
        assertThat(supplement(result).get("errorCode")).isEqualTo("MCP_NO_CONTENT");
        verify(legalReferenceRepository, never()).insert(anyString(), anyString(), anyString(),
                anyString(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }
}
