package com.contractreview.model;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.common.Json;
import com.contractreview.gateway.UncertainSendException;
import com.contractreview.persistence.ConfigRepository.ModelProfile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型适配器（T2.6 / 阶段⑥真实接入）。
 *
 * <p>封装真实模型单次调用（OpenAI 兼容，当前接 DeepSeek）：禁用自动重试、显式超时、
 * 出站仅发送已组装的消息与工具清单。凭证走 {@code app.deepseek.*}（环境变量），
 * 绝不硬编码。真实模型未启用或未配置凭证时返回稳定错误码。</p>
 */
@Component
public class ChatModelAdapter {

    private final RestClient restClient;
    private final String apiKey;
    private final String model;
    private final double inputPriceYuanPerMillion;
    private final double outputPriceYuanPerMillion;
    private final JsonMapper mapper = Json.MAPPER;

    public ChatModelAdapter(
            @Value("${app.deepseek.api-key:}") String apiKey,
            @Value("${app.deepseek.base-url:https://api.deepseek.com}") String baseUrl,
            @Value("${app.deepseek.model:deepseek-chat}") String model,
            @Value("${app.deepseek.input-price-yuan-per-million:0}") double inputPriceYuanPerMillion,
            @Value("${app.deepseek.output-price-yuan-per-million:0}") double outputPriceYuanPerMillion,
            @Value("${app.deepseek.connect-timeout:30s}") Duration connectTimeout,
            @Value("${app.deepseek.read-timeout:180s}") Duration readTimeout) {
        this.apiKey = apiKey;
        this.model = model;
        this.inputPriceYuanPerMillion = inputPriceYuanPerMillion;
        this.outputPriceYuanPerMillion = outputPriceYuanPerMillion;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        // 超时可通过 app.deepseek.* 覆盖（与 PythonClient 的 python-service.* 风格一致）。
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }

    /**
     * 真实模型单次调用（OpenAI 兼容 {@code /chat/completions}）。
     *
     * @return {@code {message, usage:{input_tokens, output_tokens, cost_micro, cost_known}, model}}
     */
    public Map<String, Object> call(ModelProfile profile, List<Map<String, Object>> messages,
            List<Map<String, Object>> tools) {
        if (!profile.enabled()) {
            throw new ConflictException(ErrorCode.MODEL_DISABLED, "模型已禁用：" + profile.profileCode());
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new ConflictException(ErrorCode.MODEL_DISABLED, "未配置 DEEPSEEK_API_KEY，无法调用真实模型");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        if (tools != null && !tools.isEmpty()) {
            body.put("tools", tools);
            body.put("tool_choice", "auto");
        }

        JsonNode resp;
        try {
            resp = restClient.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .exchange((request, response) -> {
                        try {
                            JsonNode node = mapper.readTree(response.getBody());
                            if (response.getStatusCode().isError()) {
                                throw new ConflictException(ErrorCode.MODEL_ERROR,
                                        "DeepSeek 调用失败：" + node.path("error").path("message").asText("未知错误"));
                            }
                            return node;
                        } catch (JacksonException e) {
                            throw new ConflictException(ErrorCode.MODEL_ERROR, "DeepSeek 响应不是合法 JSON");
                        }
                    });
        } catch (ConflictException e) {
            throw e;
        } catch (Exception e) {
            // 读超时：请求可能已送达、响应丢失，禁止自动重发（会重复计费）；
            // 交给 ModelGatewayService 的 UNCERTAIN 分支 → external_call 保持预留、run 转 PENDING。
            if (isTimeout(e)) {
                throw new UncertainSendException("DeepSeek 调用超时，发送结果不明，禁止自动重发", e);
            }
            throw new ConflictException(ErrorCode.MODEL_ERROR, "DeepSeek 调用异常：" + e.getMessage());
        }

        // 解析 choices[0].message → {role, content, tool_calls}
        JsonNode msgNode = resp.path("choices").path(0).path("message");
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        JsonNode content = msgNode.path("content");
        message.put("content", content.isNull() || content.isMissingNode() ? null : content.asText());
        JsonNode toolCalls = msgNode.path("tool_calls");
        if (toolCalls.isArray() && toolCalls.size() > 0) {
            message.put("tool_calls", mapper.convertValue(toolCalls, new TypeReference<>() {}));
        }

        // 用量与费用：单价（元/百万 token）× tokens = 微单位费用（1 元 = 1,000,000 微）
        int inputTokens = resp.path("usage").path("prompt_tokens").asInt(0);
        int outputTokens = resp.path("usage").path("completion_tokens").asInt(0);
        // 单价必须两者齐全才算费用已知：缺任一方，其 token 会按 0 计费而低估费用，
        // 应落入未知费用路径（cost_micro=null），而非误记 cost_known=true。
        boolean costKnown = inputPriceYuanPerMillion > 0 && outputPriceYuanPerMillion > 0;
        long costMicro = Math.round(inputTokens * inputPriceYuanPerMillion
                + outputTokens * outputPriceYuanPerMillion);

        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("input_tokens", inputTokens);
        usage.put("output_tokens", outputTokens);
        usage.put("cost_known", costKnown);
        usage.put("cost_micro", costKnown ? costMicro : null);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", message);
        result.put("usage", usage);
        result.put("model", model);
        return result;
    }

    /** 超时判定（含连接/读取超时；连接未建立也可按保守的 UNCERTAIN 处理，避免重复计费）。 */
    private static boolean isTimeout(Throwable exception) {
        for (Throwable t = exception; t != null; t = t.getCause()) {
            if (t instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
