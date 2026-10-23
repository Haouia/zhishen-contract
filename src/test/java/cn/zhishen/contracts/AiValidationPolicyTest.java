package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AiValidationPolicyTest {
    @TempDir Path directory;final ObjectMapper json=new ObjectMapper();
    final ModelSettings model=new ModelSettings("http",java.net.URI.create("http://127.0.0.1:12345/chat/completions"),"test","test",true,true,null,null,8192,131072);
    Map<String,Object> costs(){return Map.of("enabled",true,"input_per_million","1","output_per_million","2");}
    AiValidationPolicy policy(String content)throws Exception{
        var value=new LinkedHashMap<String,Object>();value.put("format_version",1);value.put("batch_id",AiValidationPolicy.BATCH);value.put("state","approved");value.put("environment","synthetic-test");value.put("limit_cny","30");value.put("max_calls",15);value.put("input_price_per_million","1");value.put("output_price_per_million","2");value.put("pricing_reference","DEMO-PRICE-001");value.put("allowed_input_hashes",List.of(Values.sha(content)));
        String body=json.writeValueAsString(value);Path file=directory.resolve("policy.json");Files.writeString(file,body);return new AiValidationPolicy(file.toString(),Values.sha(body));
    }
    @Test void pinnedFictionalInputAndPricesAreRequired()throws Exception{var policy=policy("虚构正文");assertEquals(AiValidationPolicy.BATCH,policy.require("虚构正文",model,costs()).path("batch_id").asText());assertThrows(ApiException.class,()->policy.require("未获准正文",model,costs()));assertThrows(ApiException.class,()->policy.require("虚构正文",model,Map.of("enabled",false)));}
    @Test void fileChangesAndPriceDriftRejectBeforeCalls()throws Exception{var policy=policy("虚构正文");assertThrows(ApiException.class,()->policy.require("虚构正文",model,Map.of("enabled",true,"input_per_million","2","output_per_million","2")));Files.writeString(directory.resolve("policy.json"),"{}");assertThrows(ApiException.class,()->policy.require("虚构正文",model,costs()));}
    @Test void remoteAnalysisCannotUseTheLoopbackException(){var remote=new ModelSettings("http",java.net.URI.create("https://api.deepseek.com/chat/completions"),"test","deepseek-flash",true,false,null,null,8192,131072);assertThrows(ApiException.class,()->new AiValidationPolicy("","").require("虚构正文",remote,costs()));assertNull(new AiValidationPolicy("","").require("虚构正文",model,costs()));}
    PilotModelJournal.State state(Map<String,JsonNode> claims){return new PilotModelJournal.State(0,"0".repeat(64),Map.of(),claims,Map.of(),Map.of());}
    JsonNode claim(JsonNode budget,String amount){var result=json.createObjectNode();result.set("validation_budget",budget);result.set("cost",json.createObjectNode().put("reserved_amount",amount));return result;}
    @Test void lifetimeLimitDoesNotDependOnUsersDaysOrRestart()throws Exception{
        JsonNode budget=policy("虚构正文").require("虚构正文",model,costs());var claims=new LinkedHashMap<String,JsonNode>();for(int i=0;i<15;i++)claims.put(UUID.randomUUID().toString(),claim(budget,"0.01"));
        assertEquals("AI_VALIDATION_BUDGET_EXHAUSTED",assertThrows(ApiException.class,()->AiValidationPolicy.checkLifetimeBudget(state(claims),claim(budget,"0.01"))).code);
        claims.clear();claims.put("old",claim(budget,"29"));assertThrows(ApiException.class,()->AiValidationPolicy.checkLifetimeBudget(state(claims),claim(budget,"2")));
    }
    @Test void changedCampaignCannotStartAReplacementCounter()throws Exception{var budget=policy("虚构正文").require("虚构正文",model,costs());var changed=budget.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)changed).put("policy_sha256","f".repeat(64));assertEquals("AI_VALIDATION_CAMPAIGN_CHANGED",assertThrows(ApiException.class,()->AiValidationPolicy.checkLifetimeBudget(state(Map.of("prior",claim(budget,"1"))),claim(changed,"1"))).code);}
}
