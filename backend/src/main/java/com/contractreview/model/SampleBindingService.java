package com.contractreview.model;

import com.contractreview.common.Json;
import jakarta.annotation.PostConstruct;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 样本绑定服务（T2.6）。
 *
 * <p>服务端资源 {@code offline-samples.json}（由阶段① datasets/dev/bindings.json 生成）。
 * 创建 OFFLINE 审查任务时，合同版本 content_sha256 必须命中绑定，否则 409
 * （SAMPLE_NOT_BOUND）。客户端文件名/声明不作为依据（FR-EXT-013）；非指定样本仍可解析预览。</p>
 */
@Service
public class SampleBindingService {

    private final JsonMapper mapper = Json.MAPPER;
    private Map<String, JsonNode> reportsBySha256 = Map.of();

    @PostConstruct
    void load() {
        try {
            ClassPathResource resource = new ClassPathResource("offline-samples.json");
            JsonNode root = mapper.readTree(resource.getInputStream());
            Map<String, JsonNode> map = new HashMap<>();
            for (JsonNode sample : root.path("samples")) {
                map.put(sample.path("contentSha256").asText(), sample.path("report"));
            }
            this.reportsBySha256 = Map.copyOf(map);
        } catch (IOException | JacksonException e) {
            throw new IllegalStateException("加载 offline-samples.json 失败", e);
        }
    }

    /** 合同内容摘要是否命中离线样本绑定。 */
    public boolean isBound(String contentSha256) {
        return reportsBySha256.containsKey(contentSha256);
    }

    /** 命中绑定则返回绑定报告（确定性四步脚本的最终输出）。 */
    public Optional<JsonNode> reportFor(String contentSha256) {
        return Optional.ofNullable(reportsBySha256.get(contentSha256));
    }
}
