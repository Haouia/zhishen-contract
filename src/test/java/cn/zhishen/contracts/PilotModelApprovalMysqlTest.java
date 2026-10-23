package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="RUN_MYSQL_TESTS",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "app.pilot.enabled=true","app.pilot.client-id=client-a","app.pilot.review-enabled=true",
        "app.pilot.admin-username=pilot_admin","app.pilot.admin-password=PilotTest2026!!","app.demo.enabled=false",
        "review.provider=http","review.external-enabled=true","review.allow-local-http=true","review.api-key=synthetic-key",
        "review.model=test-model","review.async-enabled=true","review.worker-enabled=false","review.connect-timeout=1s",
        "review.deadline=5s","review.cost-enabled=true","review.input-price-per-million=1","review.output-price-per-million=2"})
class PilotModelApprovalMysqlTest {
    static com.sun.net.httpserver.HttpServer supplier;
    static Path approvalFile,modelJournalFile;static String approvalBody,approvalHash;
    static final ObjectMapper json=new ObjectMapper();
    static final AtomicInteger calls=new AtomicInteger();
    static final String[] TABLES={"review_worker_health","model_bill_records","model_cost_ledger","review_attempts","model_daily_usage",
            "favorites","audit","sessions","notifications","comments","task_events","contract_members","tasks","review_requests",
            "reports","contract_files","versions","contracts","projects","user_invitations","users","pilot_instance"};
    static void clearDatabase(){
        String url=System.getenv("TEST_DB_URL");
        TestInstanceGuard.assertSafeTestInstance();
        try(var connection=DriverManager.getConnection(url,System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));var statement=connection.createStatement()){
            try(var row=statement.executeQuery("SELECT DATABASE()")){assertTrue(row.next());assertEquals("zhishen_test",row.getString(1));}
            for(String table:TABLES)statement.executeUpdate("DELETE FROM "+table);
        }catch(Exception error){throw new IllegalStateException("Isolated pilot model test reset failed",error);}
    }
    @DynamicPropertySource static void configure(DynamicPropertyRegistry properties)throws Exception {
        clearDatabase();
        supplier=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var fixture=new ReviewService(json);byte[] response=json.writeValueAsBytes(Map.of("model","test-model","choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",json.writeValueAsString(fixture.output(fixture.sampleContent("A")))))),"usage",Map.of("prompt_tokens",20,"completion_tokens",10,"total_tokens",30)));
        supplier.createContext("/chat/completions",exchange->{exchange.getRequestBody().readAllBytes();assertEquals("DISPATCH",json.readTree(Files.readAllLines(modelJournalFile).getLast()).path("type").asText());calls.incrementAndGet();exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,response.length);exchange.getResponseBody().write(response);exchange.close();});supplier.start();
        String endpoint="http://127.0.0.1:"+supplier.getAddress().getPort()+"/chat/completions";
        approvalFile=Files.createTempFile("synthetic-pilot-approval-",".json");
        modelJournalFile=Files.createTempFile("synthetic-pilot-model-journal-",".jsonl");
        approvalBody=json.writeValueAsString(PilotReviewApprovalTest.fixture(endpoint));Files.writeString(approvalFile,approvalBody);approvalHash=Values.sha(approvalBody);
        properties.add("spring.datasource.url",()->System.getenv("TEST_DB_URL"));properties.add("review.endpoint",()->endpoint);
        properties.add("app.pilot.review-approval-file",()->approvalFile.toString());properties.add("app.pilot.review-approval-sha256",()->approvalHash);
        properties.add("app.pilot.model-journal",()->modelJournalFile.toString());
    }
    @AfterAll static void close()throws Exception {if(supplier!=null)supplier.stop(0);if(approvalFile!=null)Files.deleteIfExists(approvalFile);if(modelJournalFile!=null)Files.deleteIfExists(modelJournalFile);clearDatabase();}
    @Autowired Db db;@Autowired ReviewService fixtures;@Autowired ReviewApplicationService jobs;
    @MockitoSpyBean PilotReviewApproval approval;
    @LocalServerPort int port;HttpClient client;String csrf;
    record Result(int status,JsonNode value){}
    Result call(String method,String path,Object body)throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15)).header("Content-Type","application/json");
        if(csrf!=null)request.header("X-CSRF-Token",csrf);
        var response=client.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
        return new Result(response.statusCode(),json.readTree(response.body()));
    }
    @BeforeEach void reset()throws Exception {
        Files.writeString(approvalFile,approvalBody);calls.set(0);
        for(String table:Arrays.copyOf(TABLES,TABLES.length-3))db.update("DELETE FROM "+table);
        client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();csrf=null;
        var login=call("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"));assertEquals(200,login.status);csrf=login.value.path("csrf").asText();
    }
    long create()throws Exception {
        var result=call("POST","/api/contracts",Map.of("title","纯虚构批准范围测试","content",fixtures.sampleContent("A"),"category","技术服务","client_id","client-a","authorization_reference","DEMO-AUTH-001"));
        assertEquals(200,result.status);return result.value.path("id").asLong();
    }
    Result queue(long cid)throws Exception {
        var version=db.one("SELECT id FROM versions WHERE contract_id=? ORDER BY number DESC LIMIT 1",cid);
        return call("POST","/api/contracts/"+cid+"/review",Map.of("version_id",version.get("id"),"external_processing_consent",true));
    }
    @Test void independentUsersCanQueueConcurrentlyWithoutConflicts()throws Exception {
        record Submission(long cid,Object version,String token,String csrf){}
        var submissions=new ArrayList<Submission>();
        for(int i=0;i<10;i++){
            long uid=db.insert("INSERT INTO users(username,password,name,role,active,created_at) VALUES(?,?,?,'member',1,UTC_TIMESTAMP())","queue_user_"+i,"not-used-by-this-test","虚构并发主体");
            String token=Values.token(),csrf=Values.token();
            db.update("INSERT INTO sessions(token,user_id,csrf,expires) VALUES(?,?,?,?)",Values.sha(token),uid,csrf,java.time.Instant.now().getEpochSecond()+3600);
            long cid=create();db.update("UPDATE contracts SET owner_id=? WHERE id=?",uid,cid);
            submissions.add(new Submission(cid,db.one("SELECT id FROM versions WHERE contract_id=?",cid).get("id"),token,csrf));
        }
        var ready=new CountDownLatch(10);var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(10)){
            var futures=new ArrayList<Future<Map<String,Object>>>();
            for(var submission:submissions)futures.add(executor.submit(()->{
                ready.countDown();assertTrue(start.await(10,TimeUnit.SECONDS));
                return jobs.review(submission.cid,Map.of("version_id",submission.version,"external_processing_consent",true),submission.token,submission.csrf);
            }));
            try{assertTrue(ready.await(10,TimeUnit.SECONDS));}finally{start.countDown();}
            for(var future:futures)assertEquals(true,future.get(20,TimeUnit.SECONDS).get("queued"));
        }
        assertEquals(10,db.count("SELECT COUNT(*) FROM review_requests WHERE status='QUEUED'"));
        assertEquals(0,db.count("SELECT COUNT(*) FROM review_attempts"));assertEquals(0,calls.get());
    }
    @Test void approvedPilotPersistsApprovalOnRequestAttemptReportAndExport()throws Exception {
        long cid=create();assertEquals(202,queue(cid).status);assertTrue(jobs.processNext("synthetic-approved-worker"));assertEquals(1,calls.get());
        for(String table:List.of("review_requests","review_attempts","reports")){
            var row=db.one("SELECT approval_reference,approval_sha256 FROM "+table+" LIMIT 1");assertEquals("DEMO-APPROVAL-001",row.get("approval_reference"));assertEquals(approvalHash,row.get("approval_sha256"));
        }
        var report=db.one("SELECT id FROM reports WHERE contract_id=?",cid);
        assertEquals("DEMO-APPROVAL-001",call("GET","/api/reports/"+report.get("id")+"/export",null).value.path("approval_reference").asText());
        assertEquals("http",jobs.publicConfiguration().get("mode"));
    }
    @Test void missingModelJournalStopsBeforeSupplierAndPreservesZeroUsage()throws Exception {
        long seed=create();assertEquals(202,queue(seed).status);assertTrue(jobs.processNext("synthetic-journal-seed"));assertEquals(1,calls.get());
        long cid=create();assertEquals(202,queue(cid).status);calls.set(0);
        Path offline=modelJournalFile.resolveSibling(modelJournalFile.getFileName()+".offline");Files.move(modelJournalFile,offline);
        try{
            assertFalse(jobs.processNext("synthetic-missing-model-journal"));assertEquals(0,calls.get());
            var request=db.one("SELECT status,error_code FROM review_requests WHERE contract_id=?",cid);assertEquals("FAILED",request.get("status"));assertEquals("MODEL_JOURNAL_UNAVAILABLE",request.get("error_code"));
            assertEquals(0,db.count("SELECT COUNT(*) FROM review_attempts WHERE contract_id_snapshot=?",cid));
            assertEquals(0,db.count("SELECT COUNT(*) FROM reports WHERE contract_id=?",cid));
        }finally{Files.move(offline,modelJournalFile);}
    }
    @Test void billMetadataIsDurableAndIdempotentWithoutCopyingFreeTextReason()throws Exception {
        long cid=create();assertEquals(202,queue(cid).status);assertTrue(jobs.processNext("synthetic-journal-bill"));
        var attempt=db.one("SELECT id FROM review_attempts WHERE contract_id_snapshot=?",cid);long aid=Values.num(attempt.get("id"));
        var body=Map.of("reference","DEMO-BILL-JOURNAL-001","amount","0.02","reason","虚构账单核对理由");
        assertEquals(200,call("POST","/api/admin/model-costs/"+aid+"/reconcile",body).status);
        byte[] bytes=Files.readAllBytes(modelJournalFile);String text=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);assertTrue(text.contains("\"type\":\"BILL\""));assertFalse(text.contains("虚构账单核对理由"));
        var bill=db.one("SELECT actor_recovery_id,reason_sha256 FROM model_bill_records WHERE attempt_id=?",aid);assertNotNull(bill.get("actor_recovery_id"));assertEquals(Values.sha(body.get("reason")),bill.get("reason_sha256"));
        assertEquals(200,call("POST","/api/admin/model-costs/"+aid+"/reconcile",body).status);assertArrayEquals(bytes,Files.readAllBytes(modelJournalFile));
    }
    @Test void missingBillJournalCannotCreateAnActualAmount()throws Exception {
        long cid=create();assertEquals(202,queue(cid).status);assertTrue(jobs.processNext("synthetic-missing-bill-journal"));
        long aid=Values.num(db.one("SELECT id FROM review_attempts WHERE contract_id_snapshot=?",cid).get("id"));
        Path offline=modelJournalFile.resolveSibling(modelJournalFile.getFileName()+".offline");Files.move(modelJournalFile,offline);
        try{
            var result=call("POST","/api/admin/model-costs/"+aid+"/reconcile",Map.of("reference","DEMO-MISSING-BILL-001","amount","0.02","reason","虚构缺失日志核对"));
            assertEquals(503,result.status);assertEquals("MODEL_JOURNAL_UNAVAILABLE",result.value.path("error").path("code").asText());
            assertEquals(0,db.count("SELECT COUNT(*) FROM model_bill_records WHERE attempt_id=?",aid));
            assertNull(db.one("SELECT actual_amount FROM model_cost_ledger WHERE attempt_id=?",aid).get("actual_amount"));
        }finally{Files.move(offline,modelJournalFile);}
    }
    @Test void explicitConsentStillRequiredAndInvalidApprovalCreatesNoRequest()throws Exception {
        long cid=create();assertEquals(400,call("POST","/api/contracts/"+cid+"/review",Map.of()).status);
        Files.delete(approvalFile);var denied=queue(cid);assertEquals(403,denied.status);assertEquals("REVIEW_APPROVAL_INVALID",denied.value.path("error").path("code").asText());
        assertEquals(0,calls.get());assertEquals(0,db.count("SELECT COUNT(*) FROM review_requests"));
    }
    @Test void approvalRevokedAfterQueueFailsBeforeAttemptOrSupplierCall()throws Exception {
        long cid=create();assertEquals(202,queue(cid).status);Files.delete(approvalFile);assertFalse(jobs.processNext("synthetic-revoked-worker"));
        var request=db.one("SELECT status,error_code FROM review_requests WHERE contract_id=?",cid);assertEquals("FAILED",request.get("status"));assertEquals("REVIEW_APPROVAL_INVALID",request.get("error_code"));
        assertEquals(0,calls.get());assertEquals(0,db.count("SELECT COUNT(*) FROM review_attempts"));assertEquals(0,db.count("SELECT COUNT(*) FROM model_cost_ledger"));
        assertEquals("disabled",jobs.publicConfiguration().get("mode"));assertEquals("async",jobs.publicConfiguration().get("processing"));
    }
    @Test void queuedRequestCannotBorrowADifferentApproval()throws Exception {
        long cid=create();assertEquals(202,queue(cid).status);db.update("UPDATE review_requests SET approval_sha256=? WHERE contract_id=?","0".repeat(64),cid);
        assertFalse(jobs.processNext("synthetic-mismatch-worker"));assertEquals(0,calls.get());
        assertEquals("REVIEW_APPROVAL_CHANGED",db.one("SELECT error_code FROM review_requests WHERE contract_id=?",cid).get("error_code"));
    }
    @Test void revocationBetweenClaimAndSendDoesNotConsumeSupplierTokens()throws Exception {
        long cid=create();assertEquals(202,queue(cid).status);var boundaries=new AtomicInteger();
        doAnswer(invocation->{if(boundaries.incrementAndGet()==2)Files.delete(approvalFile);return invocation.callRealMethod();}).when(approval).requireBound(anyString(),anyString(),eq("REVIEW"));
        assertTrue(jobs.processNext("synthetic-presend-worker"));assertEquals(2,boundaries.get());assertEquals(0,calls.get());
        var attempt=db.one("SELECT status,sent_at,total_tokens,budget_settled FROM review_attempts LIMIT 1");assertEquals("FAILED",attempt.get("status"));assertNull(attempt.get("sent_at"));assertEquals(0,Values.num(attempt.get("total_tokens")));assertEquals(1,db.count("SELECT COUNT(*) FROM review_attempts WHERE budget_settled=TRUE"));
        var ledger=db.one("SELECT status,estimated_amount FROM model_cost_ledger LIMIT 1");assertEquals("ESTIMATED",ledger.get("status"));assertEquals(0,new java.math.BigDecimal(ledger.get("estimated_amount").toString()).signum());
        String invocation=(String)db.one("SELECT invocation_id FROM review_attempts WHERE contract_id_snapshot=?",cid).get("invocation_id");int intents=0;
        for(String line:Files.readAllLines(modelJournalFile)){var record=json.readTree(line);if(invocation.equals(record.path("payload").path("invocation_id").asText())){assertEquals("CLAIM",record.path("type").asText());intents++;}}
        assertEquals(1,intents);
    }
}
