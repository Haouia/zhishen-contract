package com.contractreview.model;

import com.contractreview.common.Json;
import com.contractreview.gateway.RequestFingerprint;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 离线替身响应器（T2.6）。
 *
 * <p>Java 侧移植 Python {@code OfflineModel.reply} 的确定性四步脚本：
 * get_review_rules → read_contract_blocks → search_contract → submit_review。
 * model 固定为 {@code offline-script-not-ai}；无工具时直接返回报告文本。
 * 与契约 v1 的 model-call-response 样例逐字段对齐。</p>
 */
@Component
public class OfflineDummyResponder {

    public static final String MODEL = "offline-script-not-ai";

    private static final List<String> RULE_IDS =
            List.of("PAYMENT", "DELIVERY", "ACCEPTANCE", "IP", "LIABILITY");

    private final RequestFingerprint fingerprint;
    private final JsonMapper mapper = Json.MAPPER;

    public OfflineDummyResponder(RequestFingerprint fingerprint) {
        this.fingerprint = fingerprint;
    }

    /**
     * 生成第 {@code stepNo} 步的确定性响应。
     *
     * @param stepNo  模型调用步骤号（1 起，与 external_call.step_no 的 {@code >= 1} 对齐）
     * @param messages 对话消息（[0]=system, [1]=user，user.content 为 JSON 字符串）
     * @param report  绑定样本报告（最终 submit_review 的 arguments）
     * @param hasTools 是否提供工具清单
     * @return {@code {message, usage, model}}，字段名与契约一致
     */
    public Map<String, Object> respond(int stepNo, List<Map<String, Object>> messages,
            JsonNode report, boolean hasTools) {
        Map<String, Object> message;
        if (!hasTools) {
            message = new LinkedHashMap<>();
            message.put("role", "assistant");
            message.put("content", fingerprint.canonicalize(report));
        } else {
            String[] seqName = {"get_review_rules", "read_contract_blocks", "search_contract", "submit_review"};
            Object[] seqArgs = {
                    Map.of("rule_ids", RULE_IDS),
                    Map.of("block_ids", extractBlockIds(messages)),
                    Map.of("query", "付款"),
                    report
            };
            int idx = Math.min(Math.max(stepNo - 1, 0), 3);

            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", seqName[idx]);
            function.put("arguments", fingerprint.canonicalize(seqArgs[idx]));

            Map<String, Object> toolCall = new LinkedHashMap<>();
            toolCall.put("id", "call_" + stepNo);
            toolCall.put("type", "function");
            toolCall.put("function", function);

            message = new LinkedHashMap<>();
            message.put("role", "assistant");
            message.put("content", null);
            message.put("tool_calls", List.of(toolCall));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", message);
        result.put("usage", Map.of());
        result.put("model", MODEL);
        return result;
    }

    /**
     * 生成问答离线脚本的确定性响应（M1-1）。
     *
     * <p>两步脚本：step 1 调 {@code search_contract_history}（query=问题文本，检索用户选定
     * 合同版本）；step ≥ 2 调 {@code submit_answer}（answer 为绑定夹具，ANSWERED 的引用来自
     * step-1 检索命中的真实 doc_id 与原文，经正常工具链产生引用）。</p>
     *
     * @param answer 绑定问答夹具（{@code business_status + answer_text/insufficient_reason/needed_info}）
     */
    public Map<String, Object> respondQuestion(int stepNo, List<Map<String, Object>> messages,
            JsonNode answer, boolean hasTools) {
        Map<String, Object> message;
        if (!hasTools) {
            message = new LinkedHashMap<>();
            message.put("role", "assistant");
            message.put("content", fingerprint.canonicalize(answer));
        } else {
            String name;
            Map<String, Object> arguments;
            if (stepNo <= 1) {
                name = "search_contract_history";
                arguments = Map.of("query", extractQuestion(messages), "top_k", 5);
            } else {
                name = "submit_answer";
                arguments = buildSubmitAnswer(answer, extractCitations(messages));
            }
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", name);
            function.put("arguments", fingerprint.canonicalize(arguments));

            Map<String, Object> toolCall = new LinkedHashMap<>();
            toolCall.put("id", "call_" + stepNo);
            toolCall.put("type", "function");
            toolCall.put("function", function);

            message = new LinkedHashMap<>();
            message.put("role", "assistant");
            message.put("content", null);
            message.put("tool_calls", List.of(toolCall));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", message);
        result.put("usage", Map.of());
        result.put("model", MODEL);
        return result;
    }

    /** 组装 submit_answer 参数：ANSWERED 携带引用，其余业务结果零引用。 */
    private Map<String, Object> buildSubmitAnswer(JsonNode answer, List<Map<String, Object>> citations) {
        Map<String, Object> args = new LinkedHashMap<>();
        String status = answer.path("business_status").asText();
        args.put("business_status", status);
        switch (status) {
            case "ANSWERED" -> {
                args.put("answer_text", answer.path("answer_text").asText());
                args.put("citations", citations);
            }
            case "INSUFFICIENT" -> {
                args.put("insufficient_reason", answer.path("insufficient_reason").asText());
                args.put("citations", List.of());
            }
            case "NEEDS_INFO" -> {
                args.put("needed_info", answer.path("needed_info").asText());
                args.put("citations", List.of());
            }
            default -> {
                args.put("failure_reason", answer.path("failure_reason").asText("离线脚本无法生成回答"));
                args.put("citations", List.of());
            }
        }
        return args;
    }

    /** 从最后一条 tool 消息的检索命中提取引用（doc_id + 真实原文子串）。 */
    private List<Map<String, Object>> extractCitations(List<Map<String, Object>> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, Object> m = messages.get(i);
            if (!"tool".equals(m.get("role"))) {
                continue;
            }
            Object content = m.get("content");
            if (!(content instanceof String s)) {
                continue;
            }
            try {
                JsonNode node = mapper.readTree(s);
                List<Map<String, Object>> citations = new ArrayList<>();
                for (JsonNode hit : node.path("hits")) {
                    String docId = hit.path("docId").asText();
                    String text = hit.path("text").isNull() ? null : hit.path("text").asText();
                    if (docId != null && !docId.isBlank() && text != null && !text.isBlank()) {
                        Map<String, Object> c = new LinkedHashMap<>();
                        c.put("doc_id", docId);
                        c.put("quote", text.length() > 500 ? text.substring(0, 500) : text);
                        citations.add(c);
                    }
                }
                return citations;
            } catch (JacksonException e) {
                return List.of();
            }
        }
        return List.of();
    }

    /** 从 user 消息的 content JSON 中提取问题文本。 */
    private String extractQuestion(List<Map<String, Object>> messages) {
        for (Map<String, Object> m : messages) {
            if (!"user".equals(m.get("role"))) {
                continue;
            }
            Object content = m.get("content");
            if (!(content instanceof String s)) {
                continue;
            }
            try {
                JsonNode node = mapper.readTree(s);
                String q = node.path("question").asText();
                return q == null || q.isBlank() ? "付款" : q;
            } catch (JacksonException e) {
                return "付款";
            }
        }
        return "付款";
    }

    /** 从 user 消息的 content JSON 中提取 block_ids。 */
    private List<String> extractBlockIds(List<Map<String, Object>> messages) {
        for (Map<String, Object> m : messages) {
            if (!"user".equals(m.get("role"))) {
                continue;
            }
            Object content = m.get("content");
            if (!(content instanceof String s)) {
                continue;
            }
            try {
                JsonNode node = mapper.readTree(s);
                List<String> ids = new ArrayList<>();
                for (JsonNode id : node.path("block_ids")) {
                    ids.add(id.asText());
                }
                return ids;
            } catch (JacksonException e) {
                return List.of();
            }
        }
        return List.of();
    }
}
