package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Manual paid end-to-end acceptance: Spring HTTP API -> MySQL -> DeepSeek -> validated report. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"review.async-enabled=false","review.worker-enabled=false",
        "review.provider=http","review.external-enabled=true",
        "review.endpoint=https://api.deepseek.com/chat/completions","review.model=deepseek-flash",
        "review.allow-local-http=false","review.connect-timeout=5s","review.deadline=60s",
        "review.max-tokens=8192","app.demo.enabled=true","app.demo.password=Demo2026!!"})
class DeepSeekBusinessFlowIT {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        assertEquals("true",System.getenv("RUN_DEEPSEEK_LIVE_TEST"),
                "Set RUN_DEEPSEEK_LIVE_TEST=true to acknowledge one paid external business-flow call");
        String url=System.getenv("TEST_DB_URL");
        if(url==null||!url.matches("jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/zhishen_test(?:\\?.*)?"))
            throw new IllegalStateException("TEST_DB_URL must point to local zhishen_test; refusing any other schema");
        String key=System.getenv("DEEPSEEK_API_KEY");
        if(key==null||key.isBlank())throw new IllegalStateException("DEEPSEEK_API_KEY must be configured locally");
        r.add("spring.datasource.url",()->url);
        r.add("review.api-key",()->key);
    }

    @LocalServerPort int port;
    @Autowired Db db;
    @Autowired DemoInitializer seed;
    @Autowired ObjectMapper mapper;
    HttpClient client;
    String csrf;

    record Result(int status,JsonNode json,String raw) {}

    @BeforeEach void resetAndLogin() throws Exception {
        assertEquals("zhishen_test",db.one("SELECT DATABASE() name").get("name"));
        db.update("DELETE FROM review_worker_health");
        db.update("DELETE FROM model_bill_records");db.update("DELETE FROM model_cost_ledger");
        for(String table:List.of("review_attempts","model_daily_usage","favorites","audit","sessions","notifications","comments","tasks","review_requests","reports","versions","contracts","projects","users")) {
            db.update("DELETE FROM "+table);
            if(!Set.of("model_daily_usage","favorites","sessions").contains(table))
                db.update("ALTER TABLE "+table+" AUTO_INCREMENT=1");
        }
        seed.run();
        client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5)).build();
        Result login=call(null,"POST","/api/login",Map.of("username","demo","password","Demo2026!!"));
        assertEquals(200,login.status,login.raw);
        csrf=login.json.path("csrf").asText();
    }

    Result call(String token,String method,String path,Object data) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(90));
        request.header("Content-Type","application/json");
        if(token!=null)request.header("X-CSRF-Token",token);
        String body=data==null?null:mapper.writeValueAsString(data);
        var response=client.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
        JsonNode json;try{json=mapper.readTree(response.body());}catch(Exception e){json=mapper.createObjectNode();}
        return new Result(response.statusCode(),json,response.body());
    }

    @Test void completeBusinessFlowPersistsDeepSeekProvenanceAndReusesReport() throws Exception {
        Result bootstrap=call(csrf,"GET","/api/bootstrap",null);
        assertEquals(200,bootstrap.status,bootstrap.raw);
        assertEquals("deepseek",bootstrap.json.path("review").path("provider").asText());
        assertEquals("api.deepseek.com",bootstrap.json.path("review").path("destination_host").asText());
        assertFalse(bootstrap.raw.contains(System.getenv("DEEPSEEK_API_KEY")));

        String content=String.join("\n",
                "本合同仅为第二阶段业务链路验收使用的虚构文本，不对应任何真实主体或交易。",
                "乙方交付虚构网站源代码、部署说明与页面清单，交付范围以本段为准。",
                "甲方收到交付物后五个工作日内，按照页面清单验收并书面反馈。",
                "验收通过后十个工作日内，甲方向乙方支付全部虚构合同价款。",
                "全部价款支付后，新创作成果知识产权归甲方；乙方既有工具仍归乙方，并授予甲方项目内使用权。",
                "除故意或重大过失外，双方累计赔偿责任不超过本虚构合同总价。"
        );
        Result created=call(csrf,"POST","/api/contracts",Map.of("title","DeepSeek 第二阶段虚构验收合同","category","网站开发","content",content));
        assertEquals(200,created.status,created.raw);
        long contractId=created.json.path("id").asLong();
        Result detail=call(csrf,"GET","/api/contracts/"+contractId,null);
        long versionId=detail.json.path("versions").get(0).path("id").asLong();

        Result reviewed=call(csrf,"POST","/api/contracts/"+contractId+"/review",
                Map.of("version_id",versionId,"external_processing_consent",true));
        assertEquals(200,reviewed.status,reviewed.raw);
        assertEquals("deepseek",reviewed.json.path("provider").asText());

        detail=call(csrf,"GET","/api/contracts/"+contractId,null);
        JsonNode report=detail.json.path("reports").get(0);
        assertEquals("http",report.path("mode").asText());
        assertEquals("deepseek",report.path("provider").asText());
        assertEquals("deepseek-flash",report.path("model_name").asText());
        assertTrue(report.path("sample_id").isNull());
        assertEquals(5,report.path("output").path("checks").size());
        var request=db.one("SELECT * FROM review_requests WHERE contract_id=?",contractId);
        assertEquals("deepseek",request.get("provider"));
        assertEquals("SUCCEEDED",request.get("status"));
        assertTrue(Values.num(request.get("total_tokens"))>0);

        Result reused=call(csrf,"POST","/api/contracts/"+contractId+"/review",
                Map.of("version_id",versionId,"external_processing_consent",true));
        assertEquals(200,reused.status,reused.raw);
        assertTrue(reused.json.path("reused").asBoolean());
        assertEquals(1,Values.num(db.one("SELECT attempts FROM model_daily_usage WHERE user_id=2 AND usage_date=UTC_DATE()").get("attempts")));

        Result exported=call(csrf,"GET","/api/reports/"+report.path("id").asLong()+"/export",null);
        assertEquals(200,exported.status,exported.raw);
        assertEquals("deepseek",exported.json.path("provider").asText());
        assertTrue(exported.raw.contains("DeepSeek AI辅助分析"));
        assertFalse(exported.raw.contains(System.getenv("DEEPSEEK_API_KEY")));
        System.out.printf("DEEPSEEK_BUSINESS_FLOW_OK reportId=%d totalTokens=%d reused=true%n",
                report.path("id").asLong(),Values.num(request.get("total_tokens")));
    }
}
