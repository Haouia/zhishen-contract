package com.contractreview.service;

import com.contractreview.common.Json;
import com.contractreview.mcp.McpGatewayService;
import com.contractreview.persistence.ContractRepository.ContractBlock;
import com.contractreview.persistence.ResultRepository;
import com.contractreview.persistence.RunRepository;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 把审查版本的条款绑定到法律检索议题。供应商只接收固定的议题关键词。 */
@Service
public class ReviewClauseLegalService {

    private static final Pattern ARTICLE = Pattern.compile("^第\\s*[〇零一二三四五六七八九十百千万0-9０-９]+\\s*条");
    private static final Pattern NUMBERED = Pattern.compile("^(?:[一二三四五六七八九十]+[、．]|[0-9]+[、.)）](?![0-9]))");
    private static final Pattern TITLE_END = Pattern.compile("[。；：:，,]");

    private final RunRepository runs;
    private final ResultRepository results;
    private final McpGatewayService mcp;

    public ReviewClauseLegalService(RunRepository runs, ResultRepository results, McpGatewayService mcp) {
        this.runs = runs;
        this.results = results;
        this.mcp = mcp;
    }

    enum Topic {
        FORMATION("合同订立", "合同订立", "订立", "生效", "签章", "主体"),
        PERFORMANCE("合同履行", "履行合同", "服务", "交付", "履行", "变更"),
        PAYMENT("合同付款", "价款", "价款", "付款", "费用"),
        ACCEPTANCE("验收", "验收", "验收"),
        IP("知识产权", "知识产权归属", "知识产权", "著作权", "专利"),
        CONFIDENTIALITY("保密", "保密义务", "保密", "商业秘密"),
        LIABILITY("违约责任", "违约责任", "违约", "赔偿", "责任"),
        TERMINATION("解除与终止", "解除合同", "解除", "终止", "离职", "交接"),
        DISPUTE("争议解决", "解决争议", "争议", "仲裁", "管辖"),
        LABOR_TERM("劳动合同期限", "劳动合同期限", "劳动合同期限", "用工期限"),
        PROBATION("试用期", "试用期", "试用期"),
        WORK_DUTIES("岗位与工作地点", "工作内容和工作地点", "岗位", "工作地点", "工作内容"),
        HOURS("工时与休假", "工作时间和休息休假", "工时", "加班", "工作时间", "休假", "休息"),
        WAGES("劳动报酬", "劳动报酬", "工资", "劳动报酬", "发薪", "薪酬"),
        SOCIAL_INSURANCE("社会保险", "社会保险", "社会保险", "社保", "公积金"),
        GENERAL("通用合同约定", "合同条款");

        private final String label;
        private final String query;
        private final String[] terms;

        Topic(String label, String query, String... terms) {
            this.label = label;
            this.query = query;
            this.terms = terms;
        }

        private boolean matches(String text) {
            return Arrays.stream(terms).anyMatch(text::contains);
        }
    }

    public record Clause(String id, List<String> blockIds, String label, String topic) {}
    public record LegalPlan(List<Clause> clauses, Map<String, String> topics) {}

    /** 为模型提供可用的条款 ID 和议题，审查结果保存时仍以服务端原文分组为准。 */
    public static LegalPlan plan(List<ContractBlock> blocks, Object modelTopics) {
        Map<?, ?> choices = modelTopics instanceof Map<?, ?> map ? map : Map.of();
        boolean labor = blocks.stream().map(ContractBlock::text).anyMatch(text -> text.contains("劳动合同"));
        // shortcut: 支持可见的顶层条款编号，其他格式按提取段落展示。
        Pattern heading = blocks.stream().anyMatch(block -> ARTICLE.matcher(block.text()).find()) ? ARTICLE
                : blocks.stream().anyMatch(block -> NUMBERED.matcher(block.text()).find()) ? NUMBERED : null;
        List<Clause> clauses = new ArrayList<>();
        var group = new ArrayList<ContractBlock>();
        for (ContractBlock block : blocks) {
            if (!group.isEmpty() && (heading == null || heading.matcher(block.text()).find())) {
                clauses.add(clause(group, heading, choices, labor));
                group.clear();
            }
            group.add(block);
        }
        if (!group.isEmpty()) clauses.add(clause(group, heading, choices, labor));

        Map<String, String> topics = new LinkedHashMap<>();
        for (Topic topic : Topic.values()) topics.put(topic.name(), topic.label);
        return new LegalPlan(clauses, topics);
    }

    private static Clause clause(List<ContractBlock> blocks, Pattern heading, Map<?, ?> choices, boolean labor) {
        ContractBlock first = blocks.getFirst();
        boolean preamble = heading != null && !heading.matcher(first.text()).find();
        String label = preamble ? "合同前言" : TITLE_END.split(first.text(), 2)[0].strip();
        if (label.isBlank()) label = first.blockId();
        if (label.length() > 30) label = label.substring(0, 30) + "…";

        String text = String.join(" ", blocks.stream().map(ContractBlock::text).toList());
        Topic topic = Arrays.stream(Topic.values())
                .filter(item -> item.name().equals(choices.get(first.blockId())))
                .findFirst().orElse(null);
        if (topic == null) {
            topic = labor && label.contains("合同期限") ? Topic.LABOR_TERM : matchTopic(label);
            if (topic == Topic.GENERAL) topic = preamble ? Topic.FORMATION : matchTopic(text);
        }
        return new Clause(first.blockId(), blocks.stream().map(ContractBlock::blockId).toList(),
                label, topic.name());
    }

    private static Topic matchTopic(String text) {
        return Arrays.stream(Topic.values()).filter(topic -> topic.matches(text))
                .findFirst().orElse(Topic.GENERAL);
    }

    /**
     * 模型报告已通过验证并落库，再检索一次去重后的议题。
     * 返回 false 表示有未决外部调用，调用方必须保留当前运行状态。
     */
    public boolean lookupBeforeApproval(String runId) {
        var run = runs.findRunHeader(runId).orElse(null);
        if (run == null || !"LIVE".equals(run.mode())) return true;
        if (!"RUNNING".equals(run.status())) return false;
        var result = results.findReviewResultByRunId(runId).orElse(null);
        if (result == null) return true;

        JsonNode report = Json.MAPPER.readTree(result.reportJson());
        if (!(report.path("clauseLegal") instanceof ObjectNode legal)) return true;
        if (legal.path("lookupCompleted").asBoolean(false)) return true;
        Map<String, Object> outcomes = new LinkedHashMap<>();
        boolean canApprove = true;
        boolean serviceUnavailable = false;
        for (JsonNode clause : legal.path("clauses")) {
            String topicId = clause.path("topic").asText();
            if (outcomes.containsKey(topicId)) continue;
            Topic topic = Topic.valueOf(topicId);
            if (!canApprove || serviceUnavailable) {
                outcomes.put(topicId, Map.of("label", topic.label, "status", "SKIPPED", "references", List.of()));
                continue;
            }
            JsonNode response = Json.MAPPER.valueToTree(mcp.searchReviewTopic(runId, topic.query));
            JsonNode supplement = response.path("supplement");
            String status = supplement.path("status").asText();
            if ("IN_PROGRESS".equals(status)) return false;

            List<JsonNode> references = new ArrayList<>();
            for (JsonNode hit : response.path("results")) {
                if (!hit.path("title").asText("").isBlank() && !hit.path("snippet").asText("").isBlank()) {
                    references.add(hit);
                }
                if (references.size() == 3) break;
            }
            String errorCode = supplement.path("errorCode").asText("");
            String displayStatus = "SUCCEEDED".equals(status) ? (references.isEmpty() ? "NO_MATCH" : "FOUND") : status;
            if ("NO_MATCH".equals(displayStatus) && !response.path("results").isEmpty()) {
                displayStatus = "FAILED";
                errorCode = "MCP_NO_CONTENT";
            }
            outcomes.put(topicId, Map.of("label", topic.label, "status", displayStatus,
                    "errorCode", errorCode, "references", references));
            canApprove = !"UNCERTAIN".equals(status);
            serviceUnavailable = "FAILED".equals(status)
                    && List.of("MCP_AUTH", "MCP_UNAVAILABLE", "MCP_RATE_LIMIT", "TOOL_DISABLED").contains(errorCode);
        }
        legal.set("topics", Json.MAPPER.valueToTree(outcomes));
        legal.put("lookupCompleted", canApprove);
        results.updateReviewReport(result.id(), report.toString());
        return canApprove;
    }
}
