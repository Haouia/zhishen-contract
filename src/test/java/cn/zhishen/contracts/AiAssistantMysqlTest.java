package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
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
    "app.pilot.enabled=true","app.pilot.client-id=client-a","app.pilot.review-enabled=true","app.pilot.admin-username=pilot_admin","app.pilot.admin-password=PilotTest2026!!","app.demo.enabled=false",
    "review.provider=http","review.external-enabled=true","review.allow-local-http=true","review.api-key=synthetic-key","review.model=test-model","review.async-enabled=true","review.worker-enabled=false","review.deadline=5s","review.cost-enabled=true","review.input-price-per-million=1","review.output-price-per-million=2"})
class AiAssistantMysqlTest {
    static final ObjectMapper JSON=new ObjectMapper();static com.sun.net.httpserver.HttpServer supplier;static Path approvalFile,journal,policyFile;static String approvalBody;
    static final AtomicInteger calls=new AtomicInteger();static final AtomicReference<ObjectNode> response=new AtomicReference<>();
    static final AtomicBoolean omitUsage=new AtomicBoolean();
    static final String[] TABLES={"review_worker_health","model_bill_records","model_cost_ledger","review_attempts","model_daily_usage","favorites","audit","sessions","notifications","comments","task_events","contract_members","tasks","review_requests","reports","contract_files","versions","contracts","projects","user_invitations","users","pilot_instance"};
    static void clear(){String url=System.getenv("TEST_DB_URL");TestInstanceGuard.assertSafeTestInstance();try(var connection=DriverManager.getConnection(url,System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));var statement=connection.createStatement()){for(String table:TABLES)statement.executeUpdate("DELETE FROM "+table);}catch(Exception error){throw new IllegalStateException(error);}}
    @DynamicPropertySource static void configure(DynamicPropertyRegistry properties)throws Exception{
        clear();supplier=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        supplier.createContext("/chat/completions",exchange->{exchange.getRequestBody().readAllBytes();calls.incrementAndGet();byte[] body=JSON.writeValueAsBytes(Map.of("model","test-model","choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",JSON.writeValueAsString(response.get())))),"usage",omitUsage.get()?Map.of():Map.of("prompt_tokens",20,"completion_tokens",10,"total_tokens",30)));exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});supplier.start();
        String endpoint="http://127.0.0.1:"+supplier.getAddress().getPort()+"/chat/completions";var approval=PilotReviewApprovalTest.fixture(endpoint);approval.put("prompt_version",ReviewPromptFactory.ANALYSIS_VERSION);
        approvalFile=Files.createTempFile("assistant-approval-",".json");journal=Files.createTempFile("assistant-journal-",".jsonl");String body=JSON.writeValueAsString(approval);approvalBody=body;Files.writeString(approvalFile,body);
        var revision=AiAnalysisValidatorTest.output().path("revisions").get(0);String revised=AiAnalysisValidatorTest.CONTENT.replace(revision.path("original_text").asText(),revision.path("replacement_text").asText());
        policyFile=Files.createTempFile("assistant-policy-",".json");String policy=JSON.writeValueAsString(Map.of("format_version",1,"batch_id",AiValidationPolicy.BATCH,"state","approved","environment","synthetic-test","limit_cny","30","max_calls",15,"input_price_per_million","1","output_price_per_million","2","pricing_reference","DEMO-PRICE-001","allowed_input_hashes",List.of(Values.sha(AiAnalysisValidatorTest.CONTENT),Values.sha(revised))));Files.writeString(policyFile,policy);
        properties.add("spring.datasource.url",()->System.getenv("TEST_DB_URL"));properties.add("review.endpoint",()->endpoint);properties.add("app.pilot.review-approval-file",()->approvalFile.toString());properties.add("app.pilot.review-approval-sha256",()->Values.sha(body));properties.add("app.pilot.model-journal",()->journal.toString());
        properties.add("app.ai-validation.file",()->policyFile.toString());properties.add("app.ai-validation.sha256",()->Values.sha(policy));
    }
    @AfterAll static void close()throws Exception{if(supplier!=null)supplier.stop(0);clear();if(approvalFile!=null)Files.deleteIfExists(approvalFile);if(journal!=null)Files.deleteIfExists(journal);if(policyFile!=null)Files.deleteIfExists(policyFile);}
    @Autowired Db db;@Autowired ReviewApplicationService jobs;@LocalServerPort int port;
    @MockitoSpyBean PilotReviewApproval approval;
    record Session(HttpClient client,String csrf,long uid){} record Result(int status,JsonNode body){}
    Result api(Session session,String method,String route,Object data)throws Exception{
        var client=session==null?HttpClient.newHttpClient():session.client;var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+route)).timeout(Duration.ofSeconds(15)).header("Content-Type","application/json");if(session!=null)request.header("X-CSRF-Token",session.csrf);
        var result=client.send(request.method(method,data==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(data))).build(),HttpResponse.BodyHandlers.ofString());return new Result(result.statusCode(),JSON.readTree(result.body()));
    }
    Session login(String username,String password)throws Exception{var client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();var provisional=new Session(client,"",0);var result=api(provisional,"POST","/api/login",Map.of("username",username,"password",password));assertEquals(200,result.status);return new Session(client,result.body.path("csrf").asText(),result.body.path("user").path("id").asLong());}
    Session admin;
    @BeforeEach void reset()throws Exception{Files.writeString(approvalFile,approvalBody);for(String table:Arrays.copyOf(TABLES,TABLES.length-3))db.update("DELETE FROM "+table);db.update("DELETE FROM users WHERE username<>'pilot_admin'");calls.set(0);response.set(AiAnalysisValidatorTest.output());admin=login("pilot_admin","PilotTest2026!!");}
    Session invited(String username,String role)throws Exception{var invitation=api(admin,"POST","/api/invitations",Map.of("username",username,"name","虚构协作成员","role",role));assertEquals(200,invitation.status);assertEquals(200,api(null,"POST","/api/invitations/accept",Map.of("token",invitation.body.path("invitation_token").asText(),"new_password","SyntheticAi2026!!")).status);return login(username,"SyntheticAi2026!!");}
    long create(Session owner)throws Exception{var result=api(owner,"POST","/api/contracts",Map.of("title","虚构 AI 协作合同","category","技术服务","client_id","client-a","authorization_reference","DEMO-AI-AUTH-001","content",AiAnalysisValidatorTest.CONTENT));assertEquals(200,result.status);return result.body.path("id").asLong();}
    Map<String,Object> consent(long cid){return Map.of("version_id",db.count("SELECT id FROM versions WHERE contract_id=? ORDER BY id DESC LIMIT 1",cid),"external_processing_consent",true);}
    long analyse(Session owner,long cid)throws Exception{var queued=api(owner,"POST","/api/contracts/"+cid+"/ai-analyses",consent(cid));assertEquals(202,queued.status,queued.body.toString());long id=queued.body.path("request_id").asLong();assertTrue(jobs.processNext("assistant-test-worker"));return id;}
    JsonNode detail(Session user,long id)throws Exception{var result=api(user,"GET","/api/ai-analyses/"+id,null);assertEquals(200,result.status);return result.body;}
    Map<String,Object> selection(JsonNode analysis){return Map.of("version_id",analysis.path("version_id").asLong(),"input_hash",analysis.path("input_hash").asText(),"candidate_ids",List.of(analysis.path("candidates").get(0).path("id").asText()));}
    @Test void oneCallProducesAtomicAnalysisAndKeepsLegacyReportIndependent()throws Exception{
        long cid=create(admin),vid=((Number)consent(cid).get("version_id")).longValue();db.update("INSERT INTO review_requests(contract_id,version_id,user_id,input_hash,provider,model_name,prompt_version,policy_version,status,attempt_count,started_at,updated_at) VALUES(?,?,?,?,'http-compatible','test-model','contract-review-v1','v4.0','FAILED',1,UTC_TIMESTAMP(),UTC_TIMESTAMP())",cid,vid,admin.uid,Values.sha(AiAnalysisValidatorTest.CONTENT));
        long id=analyse(admin,cid);var result=detail(admin,id);assertEquals("SUCCEEDED",result.path("status").asText());assertEquals(8,result.path("output").path("facts").size());assertEquals(5,result.path("output").path("checks").size());assertEquals(1,result.path("candidates").size());assertEquals(0,db.count("SELECT COUNT(*) FROM reports"));assertEquals(2,db.count("SELECT COUNT(*) FROM review_requests"));
        assertEquals(1,calls.get());assertEquals(PilotModelJournal.ANALYSIS_FORMAT,JSON.readTree(Files.readAllLines(journal).getLast()).path("format").asText());
        var reused=api(admin,"POST","/api/contracts/"+cid+"/ai-analyses",consent(cid));assertEquals(200,reused.status);assertTrue(reused.body.path("reused").asBoolean());assertEquals(1,calls.get());
    }
    @Test void invalidAnalysisLeavesNoPartialArtifact()throws Exception{var invalid=AiAnalysisValidatorTest.output();((ObjectNode)invalid.path("facts").get(2)).put("value","人民币99999元");response.set(invalid);long id=analyse(admin,create(admin));assertEquals("FAILED",detail(admin,id).path("status").asText());assertEquals(0,db.count("SELECT COUNT(*) FROM contract_ai_analyses"));assertEquals(0,db.count("SELECT COUNT(*) FROM ai_revision_candidates"));assertEquals(0,db.count("SELECT COUNT(*) FROM reports"));assertEquals(30,db.count("SELECT total_tokens FROM review_attempts WHERE request_id=?",id));assertEquals("ESTIMATED",db.one("SELECT status FROM model_cost_ledger").get("status"));}
    @Test void unknownCostBlocksAnotherUserEvenAfterBusinessDeletion()throws Exception{
        long cid=create(admin);omitUsage.set(true);try{analyse(admin,cid);}finally{omitUsage.set(false);}
        assertEquals("UNRESOLVED",db.one("SELECT status FROM model_cost_ledger").get("status"));db.update("DELETE FROM contracts WHERE id=?",cid);
        Session owner=invited("ai_other_budget","member");long other=create(owner);var queued=api(owner,"POST","/api/contracts/"+other+"/ai-analyses",consent(other));assertEquals(202,queued.status);assertFalse(jobs.processNext("blocked-budget-worker"));
        assertEquals("AI_VALIDATION_COST_UNRESOLVED",detail(owner,queued.body.path("request_id").asLong()).path("error_code").asText());assertEquals(1,calls.get());assertEquals(1,db.count("SELECT COUNT(*) FROM review_attempts"));
    }
    @Test void memberReviewerAndOwnerCollaborateWithoutGivingReviewerEditRights()throws Exception{
        Session owner=invited("ai_owner","member"),reviewer=invited("ai_reviewer","reviewer"),other=invited("ai_other","member");long cid=create(owner);assertEquals(200,api(owner,"POST","/api/contracts/"+cid+"/members",Map.of("username","ai_reviewer")).status);long id=analyse(owner,cid);var analysis=detail(owner,id);String candidate=analysis.path("candidates").get(0).path("id").asText();
        assertEquals(404,api(other,"GET","/api/ai-analyses/"+id,null).status);assertEquals(403,api(owner,"POST","/api/ai-revisions/"+candidate+"/review",Map.of("decision","accepted","reason","虚构复核")).status);
        assertEquals(409,api(owner,"POST","/api/ai-analyses/"+id+"/adopt",selection(analysis)).status);assertEquals(200,api(reviewer,"POST","/api/ai-revisions/"+candidate+"/review",Map.of("decision","accepted","reason","保留金额，占位期限由业务确认。")).status);
        assertEquals(404,api(reviewer,"POST","/api/ai-analyses/"+id+"/adopt",selection(analysis)).status);assertEquals(200,api(owner,"POST","/api/ai-analyses/"+id+"/preview",selection(analysis)).status);assertEquals(1,db.count("SELECT COUNT(*) FROM versions WHERE contract_id=?",cid));
        var adopted=api(owner,"POST","/api/ai-analyses/"+id+"/adopt",selection(analysis));assertEquals(200,adopted.status);assertEquals(200,api(owner,"POST","/api/ai-analyses/"+id+"/adopt",selection(analysis)).status);assertEquals(2,db.count("SELECT COUNT(*) FROM versions WHERE contract_id=?",cid));assertFalse(detail(owner,id).path("is_latest").asBoolean());assertEquals(202,api(owner,"POST","/api/contracts/"+cid+"/ai-analyses",consent(cid)).status);assertEquals(1,calls.get());
    }
    @Test void staleCandidatesAndRevokedReviewersCannotCreateVersions()throws Exception{
        Session owner=invited("ai_owner","member"),reviewer=invited("ai_reviewer","reviewer");long cid=create(owner);api(owner,"POST","/api/contracts/"+cid+"/members",Map.of("username","ai_reviewer"));long id=analyse(owner,cid);var analysis=detail(owner,id);String candidate=analysis.path("candidates").get(0).path("id").asText();api(reviewer,"POST","/api/ai-revisions/"+candidate+"/review",Map.of("decision","accepted","reason","虚构核对"));
        api(owner,"DELETE","/api/contracts/"+cid+"/members/"+reviewer.uid,null);assertEquals(404,api(owner,"POST","/api/ai-analyses/"+id+"/preview",selection(analysis)).status);assertEquals(1,db.count("SELECT COUNT(*) FROM versions WHERE contract_id=?",cid));
        assertEquals(200,api(owner,"POST","/api/contracts/"+cid+"/versions",Map.of("content",AiAnalysisValidatorTest.CONTENT+"\n虚构补充信息。")).status);assertEquals(409,api(owner,"POST","/api/ai-analyses/"+id+"/adopt",selection(analysis)).status);assertEquals(409,api(admin,"POST","/api/ai-revisions/"+candidate+"/review",Map.of("decision","accepted","reason","旧建议不能再确认")).status);
    }
    @Test void simultaneousAdoptionCreatesExactlyOneVersion()throws Exception{
        long cid=create(admin),id=analyse(admin,cid);var analysis=detail(admin,id);String candidate=analysis.path("candidates").get(0).path("id").asText();assertEquals(200,api(admin,"POST","/api/ai-revisions/"+candidate+"/review",Map.of("decision","accepted","reason","虚构确认")).status);
        try(var executor=Executors.newFixedThreadPool(2)){var start=new CountDownLatch(1);var tasks=new ArrayList<Future<Result>>();for(int i=0;i<2;i++)tasks.add(executor.submit(()->{start.await();return api(admin,"POST","/api/ai-analyses/"+id+"/adopt",selection(analysis));}));start.countDown();for(var task:tasks)assertEquals(200,task.get(20,TimeUnit.SECONDS).status);}
        assertEquals(2,db.count("SELECT COUNT(*) FROM versions WHERE contract_id=?",cid));assertEquals(1,db.count("SELECT COUNT(*) FROM ai_revision_adoptions"));
    }
    @Test void missingConsentAndTwoPendingTasksDoNotReachSupplier()throws Exception{long cid=create(admin),other=create(admin);assertEquals(400,api(admin,"POST","/api/contracts/"+cid+"/ai-analyses",Map.of()).status);assertEquals(202,api(admin,"POST","/api/contracts/"+cid+"/ai-analyses",consent(cid)).status);assertEquals(429,api(admin,"POST","/api/contracts/"+other+"/ai-analyses",consent(other)).status);assertEquals(0,calls.get());}
    @Test void revokedAnalysisApprovalAfterClaimStopsBeforeDispatch()throws Exception{
        long cid=create(admin);var queued=api(admin,"POST","/api/contracts/"+cid+"/ai-analyses",consent(cid));assertEquals(202,queued.status);var boundaries=new AtomicInteger();
        doAnswer(invocation->{if(boundaries.incrementAndGet()==2)Files.delete(approvalFile);return invocation.callRealMethod();}).when(approval).requireBound(anyString(),anyString(),eq("AI_ANALYSIS"));
        assertTrue(jobs.processNext("assistant-revocation-worker"));assertEquals(0,calls.get());assertEquals("FAILED",db.one("SELECT status FROM review_requests WHERE id=?",queued.body.path("request_id").asLong()).get("status"));assertEquals(0,db.count("SELECT COUNT(*) FROM contract_ai_analyses"));
    }
}
