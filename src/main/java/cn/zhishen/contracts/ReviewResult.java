package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.JsonNode;

public record ReviewResult(JsonNode output, String sampleId, String modelName,
                           Long promptTokens, Long completionTokens, Long totalTokens) {}
