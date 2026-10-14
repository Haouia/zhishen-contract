package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import java.util.*;
import static cn.zhishen.contracts.Values.*;

/** One normalization policy for mock matching, prompts and evidence validation. */
@Component
public class ContractTextNormalizer {
    private final Set<Integer> spaces = new HashSet<>();
    public ContractTextNormalizer(ObjectMapper mapper) throws Exception {
        try (var in = new ClassPathResource("spec/review-contract.json").getInputStream()) {
            var policy = mapper.readTree(in);
            for (var r : policy.path("normalization").path("whitespace_ranges"))
                for (int cp=r.get(0).asInt(); cp<=r.get(1).asInt(); cp++) spaces.add(cp);
        }
    }
    public String normalize(String s) {
        scalar(s);StringBuilder b=new StringBuilder();boolean pending=false;
        for(int cp:s.codePoints().toArray()) { if(spaces.contains(cp)) { if(!b.isEmpty()) pending=true; }
            else {if(pending)b.append(' ');b.appendCodePoint(cp);pending=false;} }
        return b.toString();
    }
    public List<String> normalizeParagraphs(List<String> input) {
        List<String> p=input.stream().map(this::normalize).filter(s->!s.isEmpty()).toList();
        int n=p.stream().mapToInt(s->s.codePointCount(0,s.length())).sum();
        if(p.isEmpty() || p.size()>120 || n<1 || n>6000)throw new ApiException(400,"CONTENT_UNSUPPORTED","正文限6000字、120个非空段落");
        return p;
    }
    public String content(Map<String,Object>d) {return String.join("\n",normalizeParagraphs(Arrays.asList(text(d,"content",12000,true).split("\\r\\n|[\\n\\r\\u000b\\f\\u001c-\\u001e\\u0085\\u2028\\u2029]",-1))));}
}
