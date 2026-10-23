package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Component
public class ReviewPromptFactory {
    public static final String VERSION="contract-review-v1";
    public static final String POLICY_VERSION="v4.0";
    public static final String ANALYSIS_VERSION="contract-assistant-v1";
    private static final String INPUT_SCHEMA="contract_paragraphs:[paragraph_no,text]";
    private final String system,analysisSystem;
    private final ObjectMapper mapper;
    public ReviewPromptFactory(ObjectMapper mapper) throws Exception {
        this.mapper=mapper;
        try(var in=new ClassPathResource("prompts/contract-review-system-v1.txt").getInputStream()) {
            system=new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try(var in=new ClassPathResource("prompts/contract-assistant-system-v1.txt").getInputStream()){analysisSystem=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
    }
    public List<Map<String,String>> messages(String content) {
        return messages(content,"REVIEW");
    }
    public static String version(String kind){return "AI_ANALYSIS".equals(kind)?ANALYSIS_VERSION:VERSION;}
    public List<Map<String,String>> messages(String content,String kind) {
        var paragraphs=new ArrayList<Map<String,Object>>();
        var lines=content.split("\n");
        for(int i=0;i<lines.length;i++) paragraphs.add(Map.of("paragraph_no",i+1,"text",lines[i]));
        try {
            // Serialize untrusted text as data; never interpolate it into the system instructions.
            return List.of(Map.of("role","system","content","AI_ANALYSIS".equals(kind)?analysisSystem:system),
                    Map.of("role","user","content",mapper.writeValueAsString(Map.of("contract_paragraphs",paragraphs))));
        } catch(Exception e) { throw new IllegalStateException("Unable to encode model input"); }
    }

    /**
     * Stable across JVM processes and Jackson/map-order changes. Queued requests may be
     * consumed after a restart, so their consent fingerprint must not depend on Map.of()
     * iteration order. VERSION must be bumped when the message envelope changes.
     */
    public String configurationFingerprint() {
        return Values.sha(VERSION+"\n"+POLICY_VERSION+"\n"+INPUT_SCHEMA+"\n"+system);
    }
    public String configurationFingerprint(String kind){return "AI_ANALYSIS".equals(kind)?Values.sha(ANALYSIS_VERSION+"\n"+POLICY_VERSION+"\n"+INPUT_SCHEMA+"\n"+analysisSystem):configurationFingerprint();}
}
