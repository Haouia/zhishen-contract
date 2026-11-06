package com.contractreview.model;

import com.contractreview.common.Json;
import com.contractreview.gateway.RequestFingerprint;
import jakarta.annotation.PostConstruct;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 样本绑定服务（T2.6 / M1-1）。
 *
 * <p>服务端资源：{@code offline-samples.json}（审查报告，按合同版本 content_sha256 绑定）与
 * {@code offline-questions.json}（问答夹具，按「问题摘要 + KB 版本 + 合同版本范围」绑定）。
 * 客户端文件名/声明/问题文本均不作为启用依据——未命中绑定的 OFFLINE 请求一律拒绝
 * （SAMPLE_NOT_BOUND）。非指定样本仍可解析预览，但不得创建或执行离线替身。</p>
 */
@Service
public class SampleBindingService {

    private final JsonMapper mapper = Json.MAPPER;
    private final RequestFingerprint fingerprint;

    private Map<String, JsonNode> reportsBySha256 = Map.of();
    private Map<String, JsonNode> answersByKey = Map.of();

    public SampleBindingService(RequestFingerprint fingerprint) {
        this.fingerprint = fingerprint;
    }

    @PostConstruct
    void load() {
        try {
            reportsBySha256 = loadReviewReports();
            answersByKey = loadQuestionAnswers();
        } catch (IOException | JacksonException e) {
            throw new IllegalStateException("加载离线样本绑定失败", e);
        }
    }

    private Map<String, JsonNode> loadReviewReports() throws IOException {
        JsonNode root = mapper.readTree(new ClassPathResource("offline-samples.json").getInputStream());
        Map<String, JsonNode> map = new HashMap<>();
        for (JsonNode sample : root.path("samples")) {
            map.put(sample.path("contentSha256").asText(), sample.path("report"));
        }
        return Map.copyOf(map);
    }

    private Map<String, JsonNode> loadQuestionAnswers() throws IOException {
        JsonNode root = mapper.readTree(new ClassPathResource("offline-questions.json").getInputStream());
        Map<String, JsonNode> map = new HashMap<>();
        for (JsonNode q : root.path("questions")) {
            List<String> versionIds = new ArrayList<>();
            for (JsonNode v : q.path("contractVersionIds")) {
                versionIds.add(v.asText());
            }
            map.put(questionKey(q.path("questionText").asText(),
                    q.path("knowledgeBaseVersionId").asText(), versionIds), q.path("answer"));
        }
        return Map.copyOf(map);
    }

    /** 合同内容摘要是否命中离线审查样本绑定。 */
    public boolean isBound(String contentSha256) {
        return reportsBySha256.containsKey(contentSha256);
    }

    /** 命中则返回绑定审查报告（确定性四步脚本的最终输出）。 */
    public Optional<JsonNode> reportFor(String contentSha256) {
        return Optional.ofNullable(reportsBySha256.get(contentSha256));
    }

    /** 命中则返回绑定问答夹具（ANSWERED / INSUFFICIENT / NEEDS_INFO 的业务结果模板）。 */
    public Optional<JsonNode> answerFor(String questionText, String knowledgeBaseVersionId,
            List<String> contractVersionIds) {
        return Optional.ofNullable(answersByKey.get(
                questionKey(questionText, knowledgeBaseVersionId, contractVersionIds)));
    }

    /** 问答绑定键：问题摘要 + KB 版本 + 合同版本范围（版本 ID 排序后规范化指纹）。 */
    private String questionKey(String questionText, String kbVersionId, List<String> versionIds) {
        List<String> sorted = versionIds == null ? List.of() : versionIds.stream().sorted().toList();
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("questionText", questionText);
        canonical.put("knowledgeBaseVersionId", kbVersionId);
        canonical.put("contractVersionIds", sorted);
        return fingerprint.fingerprint(canonical);
    }
}
