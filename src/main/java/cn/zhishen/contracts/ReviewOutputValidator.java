package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import java.util.*;
import static cn.zhishen.contracts.Values.*;

/** Schema and source-quote checks, NOT a guarantee that legal reasoning is correct. */
@Component
public class ReviewOutputValidator {
    private final ObjectMapper mapper;
    private final ContractTextNormalizer normalizer;
    private final Map<String,String> ruleNames = new LinkedHashMap<>();
    public ReviewOutputValidator(ObjectMapper mapper, ContractTextNormalizer normalizer) throws Exception {
        this.mapper=mapper; this.normalizer=normalizer;
        try (var in=new ClassPathResource("spec/review-contract.json").getInputStream()) {
            var p=mapper.readTree(in);
            for(int i=0;i<p.path("rule_codes").size();i++)
                ruleNames.put(p.path("rule_codes").get(i).asText(),p.path("rule_names").get(i).asText());
        }
    }
    private static Set<String> fields(JsonNode n) {Set<String> f=new HashSet<>();n.fieldNames().forEachRemaining(f::add);return f;}
    private void required(JsonNode n,int max) {check(n!=null && n.isTextual());try { scalar(n.asText()); } catch (ApiException e) { check(false); } check(!normalizer.normalize(n.asText()).isEmpty()&&n.asText().codePointCount(0,n.asText().length())<=max);}
    private void check(boolean valid) {if(!valid)throw new ApiException(422,"MODEL_OUTPUT_INVALID","审查结果结构或证据不符合契约");}
    public JsonNode validate(JsonNode value,List<String> input) {
        var paragraphs=normalizer.normalizeParagraphs(input);
        check(value!=null && value.isObject()&&fields(value).equals(Set.of("checks")));
        var checks=value.path("checks");check(checks.isArray()&&checks.size()==5);
        var seen=new HashSet<String>();var byRule=new HashMap<String,JsonNode>();
        for(var c:checks) {
            check(c.isObject()&&fields(c).equals(Set.of("rule_code","outcome","risk_level","paragraph_no","evidence_text","reason","suggestion")));
            String code=c.path("rule_code").asText(),outcome=c.path("outcome").asText();
            check(c.path("rule_code").isTextual()&&ruleNames.containsKey(code)&&seen.add(code));
            check(c.path("outcome").isTextual()&&Set.of("RISK","MISSING","NO_ISSUE","UNCERTAIN").contains(outcome));
            required(c.get("reason"),800); if(!c.get("suggestion").isNull())required(c.get("suggestion"),800);
            var level=c.get("risk_level");var pn=c.get("paragraph_no");var evidence=c.get("evidence_text");
            if(Set.of("RISK","MISSING").contains(outcome))check(level.isTextual()&&Set.of("HIGH","MEDIUM","LOW").contains(level.asText())&&!c.get("suggestion").isNull());
            else check(level.isNull());
            if(!pn.isNull())check(pn.isIntegralNumber()&&pn.canConvertToInt()&&pn.asInt()>=1&&pn.asInt()<=paragraphs.size());
            if(!evidence.isNull())required(evidence,300);
            if(Set.of("MISSING","UNCERTAIN").contains(outcome))check(pn.isNull()&&evidence.isNull());
            else {check(pn.isNull()==evidence.isNull());if(outcome.equals("RISK"))check(!pn.isNull());if(!pn.isNull())check(paragraphs.get(pn.asInt()-1).contains(normalizer.normalize(evidence.asText())));}
            byRule.put(code,c);
        }
        ArrayNode sorted=mapper.createArrayNode();ruleNames.keySet().forEach(k->sorted.add(byRule.get(k).deepCopy()));
        ObjectNode result=mapper.createObjectNode();result.set("checks",sorted);return result;
    }
}
