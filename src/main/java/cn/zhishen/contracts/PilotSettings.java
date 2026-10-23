package cn.zhishen.contracts;

import java.util.Map;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static cn.zhishen.contracts.Values.*;

@Component
public class PilotSettings {
    private final boolean enabled;
    private final String clientId;
    private final String contractCategory;
    private final int retentionDays;
    public PilotSettings(@Value("${app.pilot.enabled:false}") boolean enabled,
                         @Value("${app.pilot.client-id:}") String clientId,
                         @Value("${app.demo.enabled:false}") boolean demoEnabled,
                         ModelSettings model,
                         @Value("${app.pilot.contract-category:技术服务}") String contractCategory,
                         @Value("${app.pilot.retention-days:90}") int retentionDays,
                         @Value("${app.pilot.review-enabled:false}") boolean reviewEnabled) {
        if(enabled && (clientId==null || !clientId.matches("[a-z0-9][a-z0-9_-]{2,39}")))
            throw new IllegalArgumentException("APP_PILOT_CLIENT_ID must be a 3-40 character lowercase identifier");
        if(enabled && (demoEnabled || (reviewEnabled?(!"http".equals(model.provider())||!model.externalEnabled()):(!"mock".equals(model.provider())||model.externalEnabled()))))
            throw new IllegalArgumentException("Pilot mode requires demo disabled and an explicitly approved review configuration");
        if(enabled && (!java.util.Set.of("网站开发","设计服务","技术服务","其他").contains(contractCategory)
                || retentionDays<1 || retentionDays>365))
            throw new IllegalArgumentException("Pilot contract category or retention days are invalid");
        this.enabled=enabled;this.clientId=clientId;this.contractCategory=contractCategory;this.retentionDays=retentionDays;
    }
    public boolean enabled() { return enabled; }
    public String configuredClientId() { return clientId; }
    public String contractCategory() { return contractCategory; }
    public String category(Map<String,Object> input) {
        String value=choice(input,"category","网站开发","设计服务","技术服务","其他");
        if(enabled&&!value.equals(contractCategory))throw new ApiException(400,"CONTRACT_TYPE_UNSUPPORTED","试点暂不接收该合同类型");
        return value;
    }
    public String authorizationReference(Map<String,Object> input) {
        if(!enabled)return null;
        String value=text(input,"authorization_reference",80,true);
        if(!value.matches("[A-Za-z0-9][A-Za-z0-9_-]{5,79}"))
            throw new ApiException(400,"AUTHORIZATION_REFERENCE_INVALID","请填写外部授权编号，不要填写合同正文");
        return value;
    }
    public java.sql.Date retentionUntil() {
        return enabled?java.sql.Date.valueOf(LocalDate.now(ZoneOffset.UTC).plusDays(retentionDays)):null;
    }
    public String clientId(Map<String,Object> input) {
        if(!enabled) return "";
        if(!clientId.equals(text(input,"client_id",40,true)))
            throw new ApiException(403,"CLIENT_REJECTED","客户标识与当前实例不符");
        return clientId;
    }
    public void requireContract(Map<String,Object> contract) {
        if(enabled && !clientId.equals(contract.get("client_id")))
            throw new ApiException(404,"NOT_FOUND","合同不存在或无权访问");
        if(enabled && contract.get("retention_until")!=null
                && LocalDate.parse(String.valueOf(contract.get("retention_until"))).isBefore(LocalDate.now(ZoneOffset.UTC)))
            throw new ApiException(404,"NOT_FOUND","合同不存在或无权访问");
    }
}
