package cn.zhishen.contracts;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Destructive fixture reset is guarded to the explicitly selected test schema only. */
@EnabledIfEnvironmentVariable(named="RUN_MYSQL_TESTS",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"review.async-enabled=false","review.worker-enabled=false","review.provider=http","review.external-enabled=true","review.allow-local-http=true","review.api-key=test-key-not-real","review.model=test-model","review.connect-timeout=100ms","review.deadline=2s","review.cost-enabled=true","review.input-price-per-million=1","review.output-price-per-million=2","review.daily-amount-limit=1","app.demo.enabled=true","app.demo.password=Demo2026!!"})
class MysqlModelReviewTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        String url=System.getenv("TEST_DB_URL");
        if(url==null||!url.matches("jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/zhishen_test(?:\\?.*)?"))throw new IllegalStateException("TEST_DB_URL must point to local zhishen_test; refusing to reset any other schema");
        r.add("spring.datasource.url",()->url);
        startModel();r.add("review.endpoint",()->"http://127.0.0.1:"+modelServer.getAddress().getPort()+"/chat/completions");
    }
    @LocalServerPort int port;
    @Autowired Db db;@Autowired DemoInitializer seed;@Autowired ObjectMapper mapper;@Autowired ReviewService review;
    HttpClient owner;String csrf;
    record Result(int status,JsonNode json,String raw,HttpHeaders headers){}
    HttpClient client(){return HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(5)).build();}
    Result raw(HttpClient c,String method,String path,String body,Map<String,String> headers)throws Exception {
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));headers.forEach(req::header);
        var res=c.send(req.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
        JsonNode node;try{node=mapper.readTree(res.body());}catch(Exception e){node=mapper.createObjectNode();}return new Result(res.statusCode(),node,res.body(),res.headers());
    }
    Result call(HttpClient c,String token,String method,String path,Object data)throws Exception {
        var h=new HashMap<String,String>();h.put("Content-Type","application/json");if(token!=null)h.put("X-CSRF-Token",token);return raw(c,method,path,data==null?null:mapper.writeValueAsString(data),h);
    }
    Result call(String method,String path,Object data)throws Exception{return call(owner,csrf,method,path,data);}
    String login(HttpClient c,String username)throws Exception {var r=call(c,null,"POST","/api/login",Map.of("username",username,"password","Demo2026!!"));assertEquals(200,r.status,r.raw);return r.json.path("csrf").asText();}
    @BeforeEach void reset()throws Exception {
        calls.set(0);delayMs=0;badEvidence=false;invalidJson=false;
        assertEquals("zhishen_test",db.one("SELECT DATABASE() name").get("name"));
        db.update("DELETE FROM review_worker_health");
        db.update("DELETE FROM model_bill_records");db.update("DELETE FROM model_cost_ledger");
        for(String table:List.of("review_attempts","model_daily_usage","favorites","audit","sessions","notifications","comments","tasks","review_requests","reports","versions","contracts","projects","users")){
            db.update("DELETE FROM "+table);if(!Set.of("model_daily_usage","favorites","sessions").contains(table))db.update("ALTER TABLE "+table+" AUTO_INCREMENT=1");
        }
        seed.run();owner=client();csrf=login(owner,"demo");
    }
    long create(String body)throws Exception {var r=call("POST","/api/contracts",Map.of("title","虚构测试合同","category","网站开发","content",body));assertEquals(200,r.status,r.raw);return r.json.path("id").asLong();}
    long create()throws Exception{return create(review.sampleContent("A"));}
    JsonNode detail(long cid)throws Exception {var r=call("GET","/api/contracts/"+cid,null);assertEquals(200,r.status,r.raw);return r.json;}

    static com.sun.net.httpserver.HttpServer modelServer;
    static ExecutorService modelExecutor;
    static java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
    static volatile int delayMs;
    static volatile boolean badEvidence,invalidJson;
    static synchronized void startModel() {
        if(modelServer!=null)return;
        try {
            modelServer=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            modelExecutor=Executors.newVirtualThreadPerTaskExecutor();modelServer.setExecutor(modelExecutor);
            modelServer.createContext("/chat/completions",exchange->{
                exchange.getRequestBody().readAllBytes();calls.incrementAndGet();
                try {
                    if(delayMs>0)Thread.sleep(delayMs);
                    var m=new ObjectMapper();var checks=m.createArrayNode();
                    for(String code:List.of("PAYMENT_TIME","ACCEPTANCE","DELIVERY_SCOPE","IP_OWNERSHIP","LIABILITY_LIMIT")){
                        var c=checks.addObject();c.put("rule_code",code);c.put("outcome","UNCERTAIN");c.putNull("risk_level");c.putNull("paragraph_no");c.putNull("evidence_text");c.put("reason","仅用于本地接口测试，需要人工确认");c.put("suggestion","请人工核对原文");
                    }
                    if(badEvidence){var c=(com.fasterxml.jackson.databind.node.ObjectNode)checks.get(0);c.put("outcome","RISK");c.put("risk_level","HIGH");c.put("paragraph_no",1);c.put("evidence_text","完全不存在的伪造证据");}
                    String output=m.writeValueAsString(Map.of("checks",checks));
                    byte[] response=(invalidJson?"invalid JSON":m.writeValueAsString(Map.of("model","test-model-snapshot","choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",output))),"usage",Map.of("prompt_tokens",10,"completion_tokens",20,"total_tokens",30)))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200,response.length);exchange.getResponseBody().write(response);
                }catch(Exception ignored){}finally{exchange.close();}
            });modelServer.start();
        } catch(Exception e){throw new IllegalStateException(e);}
    }
    @AfterAll static void stopModel(){if(modelServer!=null)modelServer.stop(0);if(modelExecutor!=null)modelExecutor.shutdownNow();}
    long version(long cid)throws Exception{return detail(cid).path("versions").get(0).path("id").asLong();}
    Map<String,Object> consent(long cid)throws Exception{return Map.of("version_id",version(cid),"external_processing_consent",true);}
    Result runReview(long cid)throws Exception{return call("POST","/api/contracts/"+cid+"/review",consent(cid));}
    void awaitCall()throws Exception{long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(calls.get()==0 && System.nanoTime()<deadline)Thread.sleep(10);assertEquals(1,calls.get());}

    @Test void consentAndVersionAreRequiredBeforeAnyCall()throws Exception{
        long cid=create("虚构的新合同正文");
        var r=call("POST","/api/contracts/"+cid+"/review",Map.of());assertEquals(400,r.status);assertEquals("MODEL_CONSENT_REQUIRED",r.json.path("error").path("code").asText());
        assertEquals(0,calls.get());assertEquals(0,db.count("SELECT COUNT(*) FROM review_requests"));
        assertEquals(409,call("POST","/api/contracts/"+cid+"/review",Map.of("version_id",999999,"external_processing_consent",true)).status);
    }
    @Test void realAdapterPersistsProvenanceAndReusesOneReport()throws Exception{
        long cid=create("虚构但不在固定样例中的合同正文");var r=runReview(cid);assertEquals(200,r.status,r.raw);
        var report=detail(cid).path("reports").get(0);assertEquals("http",report.path("mode").asText());assertEquals("http-compatible",report.path("provider").asText());assertTrue(report.path("sample_id").isNull());
        assertEquals("test-model-snapshot",report.path("model_name").asText());assertEquals(64,report.path("input_hash").asText().length());
        var q=db.one("SELECT * FROM review_requests WHERE contract_id=?",cid);assertEquals("SUCCEEDED",q.get("status"));assertEquals("http-compatible",q.get("provider"));assertEquals(30L,Values.num(q.get("total_tokens")));
        var cost=db.one("SELECT * FROM model_cost_ledger WHERE attempt_id=(SELECT id FROM review_attempts WHERE request_id=?)",q.get("id"));
        assertEquals("ESTIMATED",cost.get("status"));assertEquals("1.000000",cost.get("input_price").toString());assertEquals("2.000000",cost.get("output_price").toString());assertEquals("0.00005000",cost.get("estimated_amount").toString());
        assertTrue(runReview(cid).json.path("reused").asBoolean());assertEquals(1,calls.get());
        var export=call("GET","/api/reports/"+report.path("id").asLong()+"/export",null);assertEquals("http",export.json.path("mode").asText());assertEquals("http-compatible",export.json.path("provider").asText());assertTrue(export.raw.contains("AI兼容接口辅助"));
        assertFalse(export.raw.contains("test-key-not-real"));
    }
    @Test void amountBudgetRejectsBeforeSendingAndRollsBackReservations()throws Exception{
        db.update("INSERT INTO model_cost_ledger(attempt_id,user_id,usage_date,input_price,output_price,reserved_amount,status,created_at,updated_at) VALUES(999999,2,UTC_DATE(),1,2,0.99999999,'RESERVED',UTC_TIMESTAMP(),UTC_TIMESTAMP())");
        long cid=create("金额预算阻断使用的虚构合同正文");var r=runReview(cid);
        assertEquals(429,r.status,r.raw);assertEquals("MODEL_DAILY_AMOUNT_BUDGET",r.json.path("error").path("code").asText());assertEquals(0,calls.get());
        assertEquals(1,db.count("SELECT COUNT(*) FROM model_cost_ledger"));assertEquals(0,db.count("SELECT COUNT(*) FROM review_attempts"));
        var request=db.one("SELECT status,error_code FROM review_requests WHERE contract_id=?",cid);
        assertEquals("FAILED",request.get("status"));assertEquals("MODEL_DAILY_AMOUNT_BUDGET",request.get("error_code"));
        assertEquals(0,db.count("SELECT COALESCE(SUM(reserved_tokens),0) FROM model_daily_usage WHERE user_id=2"));
    }
    @Test void failedEvidenceNeverCreatesReportAndRetryNeedsConfirmation()throws Exception{
        long cid=create("虚构正文");badEvidence=true;var r=runReview(cid);assertEquals(422,r.status,r.raw);
        assertEquals(0,detail(cid).path("reports").size());assertEquals("FAILED",detail(cid).path("review_requests").get(0).path("status").asText());
        assertEquals(409,runReview(cid).status);assertEquals(1,calls.get());
        badEvidence=false;var data=new HashMap<>(consent(cid));data.put("retry_failed",true);
        assertEquals(200,call("POST","/api/contracts/"+cid+"/review",data).status);assertEquals(2,calls.get());assertEquals(2,db.count("SELECT attempt_count FROM review_requests WHERE contract_id=?",cid));
    }
    @Test void timeoutIsDurablyUncertainAndCannotRetryBlindly()throws Exception{
        long cid=create("虚构正文");delayMs=3000;var r=runReview(cid);assertEquals(504,r.status,r.raw);
        assertEquals("UNCERTAIN",detail(cid).path("review_requests").get(0).path("status").asText());
        var data=new HashMap<>(consent(cid));data.put("retry_failed",true);assertEquals(409,call("POST","/api/contracts/"+cid+"/review",data).status);assertEquals(1,calls.get());
    }
    @Test void networkWaitDoesNotLockContractAndOldVersionCannotMarkNewDraftReviewed()throws Exception{
        long cid=create("最初的虚构正文");long original=version(cid);var data=consent(cid);delayMs=1000;
        try(var executor=Executors.newSingleThreadExecutor()){
            var pending=executor.submit(()->call("POST","/api/contracts/"+cid+"/review",data));awaitCall();
            assertEquals(409,call("POST","/api/contracts/"+cid+"/review",data).status);
            assertEquals(409,call("DELETE","/api/contracts/"+cid,null).status);
            assertEquals(200,call("POST","/api/contracts/"+cid+"/versions",Map.of("content","修改后的虚构正文")).status);
            assertFalse(pending.isDone(),"Version edit should complete while model is still waiting");
            assertEquals(200,pending.get().status);
        }
        assertEquals("draft",detail(cid).path("contract").path("status").asText());
        assertEquals(original,detail(cid).path("reports").get(0).path("version_id").asLong());assertEquals(1,calls.get());
    }
    @Test void modelCallCannotOverrideHumanWorkflow()throws Exception{
        long cid=create("虚构正文");call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","人工复核","assignee_id",3,"due_date","2099-01-01"));
        assertEquals(200,runReview(cid).status);assertEquals("in_review",detail(cid).path("contract").path("status").asText());
    }
    @Test void mockHistoricalReportCannotBeMisrepresentedAsReal()throws Exception{
        assertEquals(409,runReview(3).status);assertEquals(0,calls.get());
    }
    @Test void unauthorizedUserAndInvalidCsrfCannotSendContract()throws Exception{
        long cid=create("虚构正文");var c=client();String s=login(c,"reviewer");
        assertEquals(404,call(c,s,"POST","/api/contracts/"+cid+"/review",consent(cid)).status);
        assertEquals(403,call(owner,"wrong-token","POST","/api/contracts/"+cid+"/review",consent(cid)).status);assertEquals(0,calls.get());
    }
    @Test void invalidJsonRecordsFailureWithoutFallingBackToMock()throws Exception{
        long cid=create(review.sampleContent("A"));invalidJson=true;assertEquals(422,runReview(cid).status);assertEquals(0,detail(cid).path("reports").size());assertEquals("FAILED",detail(cid).path("review_requests").get(0).path("status").asText());
    }
    @Test void dailyQuotaRejectsBeforeSending()throws Exception{
        long cid=create("虚构正文");assertEquals(200,runReview(cid).status);
        db.update("UPDATE model_daily_usage SET attempts=20 WHERE user_id=2");
        long next=create("另一份虚构正文");var r=runReview(next);assertEquals(429,r.status);assertEquals("MODEL_DAILY_QUOTA",r.json.path("error").path("code").asText());assertEquals(1,calls.get());
    }
    @Test void bootstrapExposesModeButNeverKeyOrEndpointPath()throws Exception{
        var r=call("GET","/api/bootstrap",null);assertEquals("http",r.json.path("review").path("mode").asText());assertEquals("http-compatible",r.json.path("review").path("provider").asText());assertEquals("127.0.0.1",r.json.path("review").path("destination_host").asText());assertFalse(r.raw.contains("test-key-not-real"));assertFalse(r.raw.contains("/chat/completions"));
    }
}
