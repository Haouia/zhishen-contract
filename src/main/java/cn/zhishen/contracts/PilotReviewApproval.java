package cn.zhishen.contracts;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Operator-managed approval evidence. Read again at each dispatch boundary; never cached. */
@Component
public class PilotReviewApproval {
    private final boolean pilot,enabled,secure;
    private final String client,category,file,digest,origin;
    private final ModelSettings model;
    private final ObjectMapper mapper;
    private static final Set<String> FIELDS=Set.of("format_version","environment","state","approval_reference",
            "client_id","contract_category","provider","endpoint","model","prompt_version","policy_version",
            "approved_by","approved_at","expires_at","supplier_terms_reference","data_authorization_reference",
            "quality_acceptance_reference","cost_approval_reference");
    public record Approval(String reference,String sha256) {}
    public PilotReviewApproval(@Value("${app.pilot.enabled:false}") boolean pilot,
            @Value("${app.pilot.review-enabled:false}") boolean enabled,
            @Value("${app.pilot.client-id:}") String client,
            @Value("${app.pilot.contract-category:技术服务}") String category,ModelSettings model,ObjectMapper mapper,
            @Value("${app.pilot.review-approval-file:}") String file,
            @Value("${app.pilot.review-approval-sha256:}") String digest,
            @Value("${app.public-origin:}") String origin,@Value("${app.session.secure:false}") boolean secure) {
        this.pilot=pilot;this.enabled=enabled;this.client=client;this.category=category;this.model=model;
        this.file=file;this.digest=digest;this.origin=origin;this.secure=secure;
        this.mapper=mapper.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        if(enabled&&!pilot)throw new IllegalArgumentException("Pilot review approval requires pilot mode");
        if(enabled){model.validate();current();}
    }
    public boolean enabled(){return pilot&&enabled;}
    public String fingerprint(){return !pilot?"not-pilot":enabled?digest:"disabled";}
    private ApiException denied(){return new ApiException(403,"REVIEW_APPROVAL_INVALID","模型外发批准缺失、失效或范围不符，请管理员核对");}
    public boolean approved(){if(!enabled())return false;try{current();return true;}catch(ApiException error){return false;}}
    public Approval current() {
        return current(null);
    }
    public Approval current(String kind) {
        if(!enabled())throw new ApiException(403,"REVIEW_DISABLED","试点环境尚未启用模型审查");
        try {
            if(!"http".equals(model.provider())||!model.externalEnabled()||!digest.matches("[0-9a-f]{64}"))throw denied();
            Path path=Path.of(file);
            if(!path.isAbsolute()||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw denied();
            byte[] bytes;
            try(var input=Files.newInputStream(path)){bytes=input.readNBytes(16385);}
            if(bytes.length==0||bytes.length>16384||!HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)).equals(digest))throw denied();
            JsonNode value=mapper.readTree(bytes);
            if(value==null||!value.isObject())throw denied();
            var names=new HashSet<String>();value.fieldNames().forEachRemaining(names::add);
            if(!names.equals(FIELDS)||!value.path("format_version").isInt()||value.path("format_version").intValue()!=1)throw denied();
            for(String key:FIELDS)if(!key.equals("format_version")&&(!value.path(key).isTextual()||value.path(key).asText().isBlank()||value.path(key).asText().length()>500))throw denied();
            for(String key:List.of("approval_reference","approved_by","supplier_terms_reference","data_authorization_reference","quality_acceptance_reference","cost_approval_reference"))
                if(!value.path(key).asText().matches("[A-Za-z0-9][A-Za-z0-9_-]{5,79}"))throw denied();
            if(!"approved".equals(value.path("state").asText())||!client.equals(value.path("client_id").asText())
                    ||!category.equals(value.path("contract_category").asText())||!model.providerName().equals(value.path("provider").asText())
                    ||!model.endpoint().toString().equals(value.path("endpoint").asText())||!model.model().equals(value.path("model").asText())
                    ||!Set.of(ReviewPromptFactory.VERSION,ReviewPromptFactory.ANALYSIS_VERSION).contains(value.path("prompt_version").asText())
                    ||kind!=null&&!ReviewPromptFactory.version(kind).equals(value.path("prompt_version").asText())
                    ||!ReviewPromptFactory.POLICY_VERSION.equals(value.path("policy_version").asText()))throw denied();
            Instant now=Instant.now(),from=Instant.parse(value.path("approved_at").asText()),until=Instant.parse(value.path("expires_at").asText());
            if(from.isAfter(now)||!until.isAfter(now)||!until.isAfter(from))throw denied();
            boolean local=Set.of("localhost","127.0.0.1","[::1]").contains(model.endpoint().getHost());
            String environment=value.path("environment").asText();
            if("synthetic-test".equals(environment)){
                if(!local||!model.allowLocalHttp())throw denied();
            }else if(Set.of("production","synthetic-live").contains(environment)){
                if(local||model.allowLocalHttp()||!"https".equals(model.endpoint().getScheme())||!secure||origin==null||!origin.startsWith("https://"))throw denied();
            }else throw denied();
            return new Approval(value.path("approval_reference").asText(),digest);
        }catch(ApiException error){throw error;}
        catch(Exception error){throw denied();}
    }
    public Approval requireContract(Map<String,Object> contract){
        return requireContract(contract,"REVIEW");
    }
    public boolean approved(String kind){if(!enabled())return false;try{current(kind);return true;}catch(ApiException error){return false;}}
    public Approval requireContract(Map<String,Object> contract,String kind){
        if(!pilot)return null;
        var approval=current(kind);
        if(!client.equals(contract.get("client_id"))||!category.equals(contract.get("category")))throw denied();
        return approval;
    }
    public void requireBound(String reference,String sha256){
        requireBound(reference,sha256,"REVIEW");
    }
    public void requireBound(String reference,String sha256,String kind){
        if(!pilot)return;
        var approval=current(kind);
        if(!approval.reference().equals(reference)||!approval.sha256().equals(sha256))
            throw new ApiException(403,"REVIEW_APPROVAL_CHANGED","请求对应的外发批准已变化，未发送模型");
    }
}
