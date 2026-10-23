package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Validates structure and source binding. Human review still decides semantic correctness. */
@Component
public class AiAnalysisValidator {
    static final List<String> FACTS=List.of("party_a","party_b","amount_currency","payment_trigger","payment_deadline","deliverables","acceptance","term");
    private final ReviewOutputValidator checks;private final ContractTextNormalizer normalizer;private final ObjectMapper json;
    private static final Pattern PLACEHOLDER=Pattern.compile("[［\\[]待确认[^］\\]]{0,100}[］\\]]");
    private static final Pattern NUMBER=Pattern.compile("[0-9]+(?:[.,:/%％-][0-9]+)*(?:个工作日|工作日|万元|亿元|美元|元|年|月|日|天|%|％)?|[零〇一二三四五六七八九十百千万亿两壹贰叁肆伍陆柒捌玖拾佰仟]+(?=[元圆万亿年月日天%％])|人民币|美元|欧元|港元|CNY|USD|EUR|HKD");
    public AiAnalysisValidator(ReviewOutputValidator checks,ContractTextNormalizer normalizer,ObjectMapper json){this.checks=checks;this.normalizer=normalizer;this.json=json;}
    static void require(boolean valid){if(!valid)throw new ApiException(422,"AI_ANALYSIS_INVALID","分析结构、原文引用或修改事实校验失败，未保存分析");}
    static void fields(JsonNode value,Set<String> expected){require(value!=null&&value.isObject());var actual=new HashSet<String>();value.fieldNames().forEachRemaining(actual::add);require(actual.equals(expected));}
    static String text(JsonNode value,int maximum){require(value!=null&&value.isTextual());String result=value.asText();Values.scalar(result);require(!result.isBlank()&&result.codePointCount(0,result.length())<=maximum);return result;}
    static List<String> numbers(String text){var result=new ArrayList<String>();var match=NUMBER.matcher(PLACEHOLDER.matcher(text).replaceAll(""));while(match.find())result.add(match.group());Collections.sort(result);return result;}
    public JsonNode validate(JsonNode output,String content){
        var paragraphs=normalizer.normalizeParagraphs(Arrays.asList(content.split("\n")));fields(output,Set.of("facts","checks","revisions"));
        var checked=checks.validate(json.createObjectNode().set("checks",output.get("checks")),paragraphs);
        var facts=output.path("facts");require(facts.isArray()&&facts.size()==8);var seen=new HashSet<String>();var parties=new ArrayList<String>();
        var partyNames=Pattern.compile("(?:甲方|乙方)[：:]\\s*([^。；;\\n]{1,100})").matcher(content);while(partyNames.find())parties.add(partyNames.group(1).trim());
        for(var fact:facts){
            fields(fact,Set.of("field","status","value","evidence"));String key=text(fact.get("field"),40),status=text(fact.get("status"),16);
            require(FACTS.contains(key)&&seen.add(key)&&Set.of("PRESENT","MISSING","AMBIGUOUS").contains(status));var evidence=fact.path("evidence");require(evidence.isArray()&&evidence.size()<=8);
            boolean matched=false;String value="PRESENT".equals(status)?text(fact.get("value"),800):null;
            if(value==null)require(fact.path("value").isNull());
            for(var source:evidence){fields(source,Set.of("paragraph_no","quote"));var number=source.path("paragraph_no");require(number.isInt()&&number.asInt()>0&&number.asInt()<=paragraphs.size());String quote=text(source.get("quote"),800);require(paragraphs.get(number.asInt()-1).contains(quote));if(value!=null&&quote.contains(value))matched=true;}
            require("MISSING".equals(status)?evidence.isEmpty():!evidence.isEmpty());if(value!=null){require(matched);if(key.equals("party_a")||key.equals("party_b"))parties.add(value);}
        }
        var revisions=output.path("revisions");require(revisions.isArray()&&revisions.size()<=5);var paragraphsSeen=new HashSet<Integer>();
        for(var revision:revisions){
            fields(revision,Set.of("rule_code","paragraph_no","original_text","replacement_text","reason"));String code=text(revision.get("rule_code"),32);var number=revision.path("paragraph_no");
            require(number.isInt()&&number.asInt()>0&&number.asInt()<=paragraphs.size()&&paragraphsSeen.add(number.asInt()));
            String original=text(revision.get("original_text"),6000),replacement=text(revision.get("replacement_text"),1200);text(revision.get("reason"),800);
            require(original.equals(paragraphs.get(number.asInt()-1))&&!original.equals(replacement)&&replacement.chars().noneMatch(Character::isISOControl)&&replacement.indexOf('\u2028')<0&&replacement.indexOf('\u2029')<0);
            require(numbers(original).equals(numbers(replacement)));for(String party:parties)require(original.contains(party)==replacement.contains(party));
            boolean risk=false;for(var check:checked.path("checks"))if(code.equals(check.path("rule_code").asText())&&"RISK".equals(check.path("outcome").asText())&&number.asInt()==check.path("paragraph_no").asInt())risk=true;require(risk);
        }
        ObjectNode result=output.deepCopy();result.set("checks",checked.get("checks"));return result;
    }
}
