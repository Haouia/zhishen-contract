package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class PilotReviewApprovalTest {
    @TempDir Path directory;
    final ObjectMapper mapper=new ObjectMapper();
    final ModelSettings model=new ModelSettings("http",URI.create("http://127.0.0.1:18888/chat/completions"),"synthetic-key","test-model",true,true,Duration.ofSeconds(1),Duration.ofSeconds(5),4096,131072);
    static Map<String,Object> fixture(String endpoint){
        var value=new LinkedHashMap<String,Object>();
        value.put("format_version",1);value.put("environment","synthetic-test");value.put("state","approved");
        value.put("approval_reference","DEMO-APPROVAL-001");value.put("client_id","client-a");value.put("contract_category","技术服务");
        value.put("provider","http-compatible");value.put("endpoint",endpoint);value.put("model","test-model");
        value.put("prompt_version",ReviewPromptFactory.VERSION);value.put("policy_version",ReviewPromptFactory.POLICY_VERSION);
        value.put("approved_by","DEMO-OPERATOR");value.put("approved_at",Instant.now().minusSeconds(60).toString());value.put("expires_at",Instant.now().plusSeconds(3600).toString());
        for(String name:List.of("supplier_terms_reference","data_authorization_reference","quality_acceptance_reference","cost_approval_reference"))value.put(name,"DEMO-EVIDENCE-001");
        return value;
    }
    Path file(){return directory.resolve("approval.json");}
    String write(Map<String,Object> value)throws Exception {String body=mapper.writeValueAsString(value);Files.writeString(file(),body);return Values.sha(body);}
    PilotReviewApproval policy(String digest){return new PilotReviewApproval(true,true,"client-a","技术服务",model,mapper,file().toString(),digest,"",false);}
    @Test void disabledByDefaultAndUnavailableOutsidePilot(){
        var policy=new PilotReviewApproval(true,false,"client-a","技术服务",model,mapper,"","","",false);
        assertFalse(policy.approved());assertEquals("REVIEW_DISABLED",assertThrows(ApiException.class,policy::current).code);
        assertThrows(IllegalArgumentException.class,()->new PilotReviewApproval(false,true,"client-a","技术服务",model,mapper,"","","",false));
    }
    @Test void validApprovalBindsContractAndExactRequestFingerprint()throws Exception {
        String digest=write(fixture(model.endpoint().toString()));var policy=policy(digest);
        assertTrue(policy.approved());assertEquals(digest,policy.requireContract(Map.of("client_id","client-a","category","技术服务")).sha256());
        assertDoesNotThrow(()->policy.requireBound("DEMO-APPROVAL-001",digest));
        assertEquals("REVIEW_APPROVAL_CHANGED",assertThrows(ApiException.class,()->policy.requireBound("DEMO-OLD",digest)).code);
        assertThrows(ApiException.class,()->policy.requireBound("DEMO-APPROVAL-001","0".repeat(64)));
        assertThrows(ApiException.class,()->policy.requireContract(Map.of("client_id","client-b","category","技术服务")));
        assertThrows(ApiException.class,()->policy.requireContract(Map.of("client_id","client-a","category","网站开发")));
    }
    @ParameterizedTest @CsvSource({"state,draft","environment,production","client_id,client-b","contract_category,网站开发",
            "provider,deepseek","endpoint,https://unapproved.example.test/chat/completions","model,another-model",
            "prompt_version,old-prompt","policy_version,old-policy","approved_by,?","approval_reference,?",
            "supplier_terms_reference,?","data_authorization_reference,?","quality_acceptance_reference,?","cost_approval_reference,?",
            "approved_at,2099-01-01T00:00:00Z","expires_at,2000-01-01T00:00:00Z"})
    void rejectsWrongScopeOrIncompleteEvidence(String field,String wrong)throws Exception {
        var value=fixture(model.endpoint().toString());value.put(field,wrong);String digest=write(value);
        assertEquals("REVIEW_APPROVAL_INVALID",assertThrows(ApiException.class,()->policy(digest)).code);
    }
    @Test void missingUnknownDuplicateTrailingAndOversizedDocumentsAreRejected()throws Exception {
        var value=fixture(model.endpoint().toString());value.remove("quality_acceptance_reference");String missing=write(value);assertThrows(ApiException.class,()->policy(missing));
        value=fixture(model.endpoint().toString());value.put("extra","not-allowed");String unknown=write(value);assertThrows(ApiException.class,()->policy(unknown));
        for(String body:List.of("{\"state\":\"approved\",\"state\":\"draft\"}",mapper.writeValueAsString(fixture(model.endpoint().toString()))+" {}"," ".repeat(16385))){Files.writeString(file(),body);assertThrows(ApiException.class,()->policy(Values.sha(body)));}
    }
    @Test void missingTamperedOrRevokedFileStopsAnAlreadyConstructedPolicy()throws Exception {
        String digest=write(fixture(model.endpoint().toString()));var policy=policy(digest);
        Files.delete(file());assertFalse(policy.approved());assertThrows(ApiException.class,policy::current);
        var value=fixture(model.endpoint().toString());value.put("state","revoked");write(value);
        assertFalse(policy.approved());assertThrows(ApiException.class,()->policy.requireBound("DEMO-APPROVAL-001",digest));
    }
    @Test void syntheticApprovalCannotSelectRemoteProviderAndProductionRequiresSecureOrigin()throws Exception {
        var remote=new ModelSettings("http",URI.create("https://model.example.test/chat/completions"),"synthetic-key","test-model",true,false,Duration.ofSeconds(1),Duration.ofSeconds(5),4096,131072);
        var value=fixture(remote.endpoint().toString());String synthetic=write(value);
        assertThrows(ApiException.class,()->new PilotReviewApproval(true,true,"client-a","技术服务",remote,mapper,file().toString(),synthetic,"https://app.example.test",true));
        value.put("environment","production");String production=write(value);
        assertThrows(ApiException.class,()->new PilotReviewApproval(true,true,"client-a","技术服务",remote,mapper,file().toString(),production,"",false));
        assertDoesNotThrow(()->new PilotReviewApproval(true,true,"client-a","技术服务",remote,mapper,file().toString(),production,"https://app.example.test",true));
    }
}
