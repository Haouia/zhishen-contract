package cn.zhishen.contracts.drafting;

import cn.zhishen.contracts.ApiException;
import cn.zhishen.contracts.ContractTextNormalizer;
import cn.zhishen.contracts.Values;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 离线 Mock 正文生成器（纯模板拼装，绝不调用模型）。
 * 四类合同结构模板真源：src/main/resources/drafting/templates-r3.json（同时是 M2 参考库模板口径）。
 * 生成结果绑定类型、我方角色、事实快照与生成规则版本。
 */
@Component
public class DraftingGenerator {
    public record Clause(String no, String title, List<String> factKeys, String body) {}
    public record Template(String templateId, String contractType, String ruleSetCode,
                           String templateVersion, List<Map<String, String>> rolePairs, List<Clause> clauses) {}

    private final ContractTextNormalizer normalizer;
    private final Map<String, Template> templates = new LinkedHashMap<>();

    public DraftingGenerator(ObjectMapper mapper, ContractTextNormalizer normalizer) throws Exception {
        this.normalizer = normalizer;
        List<Map<String, Object>> loaded;
        try (var in = new ClassPathResource("drafting/templates-r3.json").getInputStream()) {
            loaded = mapper.readValue(in, new TypeReference<List<Map<String, Object>>>() {});
        }
        for (var raw : loaded) {
            var clauses = new ArrayList<Clause>();
            for (Object c : (List<?>) raw.get("clauses")) {
                var cm = (Map<String, Object>) c;
                clauses.add(new Clause(String.valueOf(cm.get("no")), String.valueOf(cm.get("title")),
                        ((List<?>) cm.get("fact_keys")).stream().map(String::valueOf).toList(),
                        String.valueOf(cm.get("body"))));
            }
            var roles = new ArrayList<Map<String, String>>();
            for (Object r : (List<?>) raw.get("role_pairs")) {
                var rm = (Map<String, Object>) r;
                roles.add(Map.of("code", String.valueOf(rm.get("code")), "label", String.valueOf(rm.get("label"))));
            }
            var template = new Template(String.valueOf(raw.get("template_id")), String.valueOf(raw.get("contract_type")),
                    String.valueOf(raw.get("rule_set_code")), String.valueOf(raw.get("template_version")), roles, clauses);
            templates.put(template.contractType(), template);
        }
        // 模板自洽校验：四类齐全、template_id 与常量一致、事实键属于该类型、版本一致
        for (var type : DraftingTypes.TYPES) {
            var t = templates.get(type.label());
            if (t == null) throw new IllegalStateException("drafting/templates-r3.json 缺少类型 " + type.label());
            if (!t.templateId().equals(type.templateId()) || !t.templateVersion().equals(DraftingTypes.RULE_VERSION)
                    || !t.ruleSetCode().equals(type.code()))
                throw new IllegalStateException("drafting/templates-r3.json 标识与 DraftingTypes 不一致：" + type.label());
            var keys = type.facts().stream().map(DraftingTypes.Fact::key).toList();
            for (var clause : t.clauses()) {
                for (var k : clause.factKeys()) {
                    if (!keys.contains(k)) throw new IllegalStateException("模板条款引用了未知事实键：" + k);
                    if (!clause.body().contains("{" + k + "}")) throw new IllegalStateException("模板条款缺少占位符 {" + k + "}：" + type.label() + " " + clause.no());
                }
            }
        }
    }

    /** 生成条款化正文；facts 为 {fact_key → {value,status}}。 */
    public String generate(DraftingTypes.Type type, String myRole, Map<String, Map<String, String>> facts, String snapshotHash) {
        var role = DraftingTypes.requireRole(type, myRole);
        var lines = new ArrayList<String>();
        lines.add(type.label() + "合同");
        for (var clause : templates.get(type.label()).clauses()) {
            String[] bodyLines = clause.body().split("\n", -1);
            for (int i = 0; i < bodyLines.length; i++) {
                String rendered = render(type, facts, role, bodyLines[i]);
                lines.add(i == 0 ? clause.no() + " " + clause.title() : rendered);
                if (i > 0) lines.set(lines.size() - 1, rendered);
            }
        }
        lines.add("【生成信息】类型：" + type.label() + " · 我方角色：" + myRole
                + " · 生成规则版本：" + DraftingTypes.RULE_VERSION + " · 事实快照：" + snapshotHash.substring(0, 12)
                + " · 本草稿须经人工核对后方可签署");
        var joined = String.join("\n", lines);
        try {
            return String.join("\n", normalizer.normalizeParagraphs(Arrays.asList(joined.split("\n", -1))));
        } catch (ApiException e) {
            throw new ApiException(422, "GENERATION_INVALID", "生成正文超出 6000 字/120 段限制，请精简事实内容");
        }
    }

    private String render(DraftingTypes.Type type, Map<String, Map<String, String>> facts,
                          DraftingTypes.Role role, String line) {
        String text = line;
        for (var fact : type.facts()) {
            String placeholder = "{" + fact.key() + "}";
            if (!text.contains(placeholder)) continue;
            var f = facts.get(fact.key());
            String value = f == null ? null : f.get("value");
            String status = f == null ? "missing" : f.get("status");
            String rendered;
            if (value != null && !value.isBlank() && ("filled".equals(status) || "conflict".equals(status))) {
                rendered = value;
                if (fact.key().equals(role.factKey())) rendered += "（我方）";
            } else {
                rendered = "【待填写：" + fact.label() + "】";
            }
            text = text.replace(placeholder, rendered);
        }
        return text;
    }
}
