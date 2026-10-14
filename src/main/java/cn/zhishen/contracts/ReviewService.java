package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import java.util.*;
import static cn.zhishen.contracts.Values.*;

/** Java owns normalization and validation; mock review never requires Python. */
@Service
public class ReviewService {
    private final ObjectMapper mapper;
    private final JsonNode fixtures, policy;
    private final ContractTextNormalizer normalizer;
    private final ReviewOutputValidator validator;
    public final Map<String,JsonNode> samples=new TreeMap<>();
    public final Map<String,String> ruleNames=new LinkedHashMap<>();
    private final String[] names={"付款期限待明确","验收标准待协商","交付范围待界定","知识产权边界","责任范围与上限","五项基准样例","附件缺失待复核","条款疑似缺失"};
    public ReviewService(ObjectMapper mapper) throws Exception {
        this.mapper=mapper;
        normalizer=new ContractTextNormalizer(mapper);
        validator=new ReviewOutputValidator(mapper,normalizer);
        try(var f=new ClassPathResource("fixtures/mock-fixtures.json").getInputStream();var p=new ClassPathResource("spec/review-contract.json").getInputStream()) {
            fixtures=mapper.readTree(f);policy=mapper.readTree(p);
        }
        for(int i=0;i<policy.path("rule_codes").size();i++)ruleNames.put(policy.path("rule_codes").get(i).asText(),policy.path("rule_names").get(i).asText());
        fixtures.fields().forEachRemaining(e->{var f=e.getValue();samples.put(f.path("sample_id").asText(),f);
            var paragraphs=new ArrayList<String>();f.path("paragraphs").forEach(p->paragraphs.add(p.asText()));
            if(!sha(String.join("\n",normalizeParagraphs(paragraphs))).equals(e.getKey()))throw new IllegalStateException("Fixture hash mismatch");
            validate(f.path("model_output"),paragraphs);
        });
    }
    public String normalize(String s) { return normalizer.normalize(s); }
    public List<String> normalizeParagraphs(List<String> input) { return normalizer.normalizeParagraphs(input); }
    public String content(Map<String,Object> d) { return normalizer.content(d); }
    public String sampleContent(String sid) {var p=new ArrayList<String>();samples.get(sid).path("paragraphs").forEach(n->p.add(n.asText()));return String.join("\n",p);}
    public JsonNode fixture(String content) {
        var f=fixtures.get(sha(String.join("\n",normalizeParagraphs(Arrays.asList(content.split("\n"))))));
        if(f==null)throw new ApiException(422,"MOCK_SAMPLE_UNAVAILABLE","这份正文不是预设虚构样例。请到模板中心选用 A–H 样例体验模拟审查。");return f;
    }
    public JsonNode output(String content) {var f=fixture(content);return validate(f.path("model_output"),Arrays.asList(content.split("\n")));}
    public JsonNode parse(String json) {try{return mapper.readTree(json);}catch(Exception e){throw new IllegalStateException("Stored report invalid",e);}}
    public String json(Object value) {try{return mapper.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    public List<Map<String,Object>> templates(Set<String> favorites) {
        var out=new ArrayList<Map<String,Object>>();int i=0;
        for(String sid:samples.keySet())out.add(Map.of("id",sid,"name",names[i++],"content",sampleContent(sid),"favorite",favorites.contains(sid)));
        return out;
    }
    public JsonNode validate(JsonNode value,List<String> input) { return validator.validate(value,input); }
}
