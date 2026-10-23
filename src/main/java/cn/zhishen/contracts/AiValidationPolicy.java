package cn.zhishen.contracts;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.math.*;
import java.nio.file.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** A pinned fictional-data campaign; the durable CLAIM log is its conservative lifetime counter. */
@Component
public class AiValidationPolicy {
    public static final String BATCH="AI-ASSISTANT-DEV-001";
    private final String file,digest;
    private final ObjectMapper json=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    public AiValidationPolicy(@Value("${app.ai-validation.file:}")String file,@Value("${app.ai-validation.sha256:}")String digest){this.file=file;this.digest=digest;}
    public String fingerprint(){return file.isBlank()?"none":digest;}
    private ApiException denied(){return new ApiException(403,"AI_VALIDATION_POLICY_INVALID","虚构资料验证范围或计费快照缺失、失效，请管理员核对");}
    public JsonNode require(String content,ModelSettings model,Map<String,Object> costs){
        boolean local=Set.of("localhost","127.0.0.1","[::1]").contains(model.endpoint().getHost());
        if(file.isBlank()&&local)return null;
        try{
            Path path=Path.of(file);if(!path.isAbsolute()||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.size(path)>32768||!digest.matches("[0-9a-f]{64}"))throw denied();
            byte[] bytes=Files.readAllBytes(path);if(!Values.sha(new String(bytes,java.nio.charset.StandardCharsets.UTF_8)).equals(digest))throw denied();var value=json.readTree(bytes);
            PilotModelJournal.fields(value,Set.of("format_version","batch_id","state","environment","limit_cny","max_calls","input_price_per_million","output_price_per_million","pricing_reference","allowed_input_hashes"));
            if(!value.path("format_version").isInt()||value.path("format_version").asInt()!=1||!BATCH.equals(value.path("batch_id").asText())||!"approved".equals(value.path("state").asText())||!(local?"synthetic-test":"synthetic-live").equals(value.path("environment").asText())||!"30".equals(value.path("limit_cny").asText())||!value.path("max_calls").isInt()||value.path("max_calls").asInt()!=15)throw denied();
            String reference=PilotModelJournal.string(value,"pricing_reference",300);var hashes=value.path("allowed_input_hashes");
            if(!hashes.isArray()||hashes.isEmpty()||hashes.size()>12)throw denied();boolean allowed=false;var unique=new HashSet<String>();
            for(var hash:hashes){if(!hash.isTextual()||!hash.asText().matches("[0-9a-f]{64}")||!unique.add(hash.asText()))throw denied();if(hash.asText().equals(Values.sha(content)))allowed=true;}
            if(!allowed||!Boolean.TRUE.equals(costs.get("enabled")))throw denied();
            for(var pair:List.of(Map.entry("input_price_per_million","input_per_million"),Map.entry("output_price_per_million","output_per_million"))){
                var price=PilotModelJournal.money(value,pair.getKey(),6);if(price.signum()<=0||price.compareTo(new BigDecimal(costs.get(pair.getValue()).toString()))!=0)throw denied();
            }
            var snapshot=json.createObjectNode();snapshot.put("batch_id",BATCH);snapshot.put("policy_sha256",digest);snapshot.put("limit_cny","30");snapshot.put("max_calls",15);snapshot.put("pricing_reference",reference);return snapshot;
        }catch(ApiException error){throw error;}catch(Exception error){throw denied();}
    }
    static void checkLifetimeBudget(PilotModelJournal.State state,JsonNode payload){
        var budget=payload.path("validation_budget");if(budget.isMissingNode()||budget.isNull())return;
        int calls=0;BigDecimal reserved=BigDecimal.ZERO;
        for(var claim:state.claims().values())if(BATCH.equals(claim.path("validation_budget").path("batch_id").asText())){
            if(!budget.equals(claim.path("validation_budget")))throw new ApiException(409,"AI_VALIDATION_CAMPAIGN_CHANGED","本轮验证政策已变化，不能重置累计预算");
            calls++;reserved=reserved.add(new BigDecimal(claim.path("cost").path("reserved_amount").asText()));
        }
        if(calls>=15||reserved.add(new BigDecimal(payload.path("cost").path("reserved_amount").asText())).compareTo(new BigDecimal("30"))>0)
            throw new ApiException(429,"AI_VALIDATION_BUDGET_EXHAUSTED","本轮累计调用或30元预留预算已用完，未发送请求");
    }
}
