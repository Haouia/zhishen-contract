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
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Destructive fixture reset is guarded to the explicitly selected test schema only. */
@EnabledIfEnvironmentVariable(named="RUN_MYSQL_TESTS",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"review.async-enabled=true","review.worker-enabled=false","review.provider=http","review.external-enabled=true","review.allow-local-http=true","review.api-key=test-key-not-real","review.model=test-model","review.connect-timeout=100ms","review.deadline=5s","review.cost-enabled=true","review.input-price-per-million=1","review.output-price-per-million=3","review.daily-amount-limit=0.15","app.demo.enabled=true","app.demo.password=Demo2026!!"})
class MysqlAsyncReviewTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        String url=System.getenv("TEST_DB_URL");
        if(url==null||!url.matches("jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/zhishen_test(?:\\?.*)?"))throw new IllegalStateException("TEST_DB_URL must point to local zhishen_test; refusing to reset any other schema");
        r.add("spring.datasource.url",()->url);
        startModel();r.add("review.endpoint",()->"http://127.0.0.1:"+modelServer.getAddress().getPort()+"/chat/completions");
    }
    @LocalServerPort int port;
    @Autowired ReviewApplicationService jobs;
    @Autowired org.springframework.context.ApplicationContext context;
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
        calls.set(0);gate.set(null);delayMs=0;badEvidence=false;invalidJson=false;omitUsage=false;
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
    static final java.util.concurrent.atomic.AtomicReference<CountDownLatch> gate=new java.util.concurrent.atomic.AtomicReference<>();
    static volatile int delayMs;
    static volatile boolean badEvidence,invalidJson,omitUsage;
    static synchronized void startModel() {
        if(modelServer!=null)return;
        try {
            modelServer=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            modelExecutor=Executors.newVirtualThreadPerTaskExecutor();modelServer.setExecutor(modelExecutor);
            modelServer.createContext("/chat/completions",exchange->{
                exchange.getRequestBody().readAllBytes();calls.incrementAndGet();
                try {
                    var wait=gate.getAndSet(null);if(wait!=null)wait.await(10,TimeUnit.SECONDS);
                    if(delayMs>0)Thread.sleep(delayMs);
                    var m=new ObjectMapper();var checks=m.createArrayNode();
                    for(String code:List.of("PAYMENT_TIME","ACCEPTANCE","DELIVERY_SCOPE","IP_OWNERSHIP","LIABILITY_LIMIT")){
                        var c=checks.addObject();c.put("rule_code",code);c.put("outcome","UNCERTAIN");c.putNull("risk_level");c.putNull("paragraph_no");c.putNull("evidence_text");c.put("reason","仅用于本地接口测试，需要人工确认");c.put("suggestion","请人工核对原文");
                    }
                    if(badEvidence){var c=(com.fasterxml.jackson.databind.node.ObjectNode)checks.get(0);c.put("outcome","RISK");c.put("risk_level","HIGH");c.put("paragraph_no",1);c.put("evidence_text","完全不存在的伪造证据");}
                    String output=m.writeValueAsString(Map.of("checks",checks));
                    byte[] response=(invalidJson?"invalid JSON":m.writeValueAsString(Map.of("model","test-model-snapshot","choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",output))),"usage",omitUsage?Map.of():Map.of("prompt_tokens",10,"completion_tokens",20,"total_tokens",30)))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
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


    long queue(long cid)throws Exception {var r=runReview(cid);assertEquals(202,r.status,r.raw);return r.json.path("request_id").asLong();}
    String state(long id)throws Exception {var r=call("GET","/api/review-requests/"+id,null);assertEquals(200,r.status,r.raw);return r.json.path("status").asText();}
    Map<String,Object> usage(){return db.one("SELECT * FROM model_daily_usage WHERE user_id=2 ORDER BY usage_date DESC LIMIT 1");}
    Map<String,Object> cost(long requestId,int attempt){return db.one("SELECT l.* FROM model_cost_ledger l JOIN review_attempts a ON a.id=l.attempt_id WHERE a.request_id=? AND a.attempt_no=?",requestId,attempt);}
    long value(Map<String,Object> row,String key){return Values.num(row.get(key));}
    Result resolve(HttpClient admin,String token,long id,String resolution)throws Exception {
        return call(admin,token,"POST","/api/review-requests/"+id+"/resolve",Map.of("resolution",resolution,"reason","本地假模型记录已人工核对","billing_acknowledged",true));
    }
    ReviewApplicationService anotherProcess(){return context.getAutowireCapableBeanFactory().createBean(ReviewApplicationService.class);}

    @Test void queuePersistsAndFreshWorkerCompletesWithSingleReport()throws Exception {
        long cid=create(),id=queue(cid);assertEquals(0,calls.get());assertEquals("QUEUED",state(id));
        assertEquals(409,call("DELETE","/api/contracts/"+cid,null).status);
        assertEquals(409,runReview(cid).status);
        assertTrue(anotherProcess().processNext("fresh-worker"));
        assertEquals("SUCCEEDED",state(id));assertEquals(1,calls.get());assertEquals(1,detail(cid).path("reports").size());
        assertEquals(0,value(usage(),"reserved_tokens"));assertEquals(30,value(usage(),"consumed_tokens"));
        assertEquals(1,db.count("SELECT COUNT(*) FROM review_attempts WHERE budget_settled=TRUE"));
        assertEquals("ESTIMATED",cost(id,1).get("status"));assertEquals("0.00007000",cost(id,1).get("estimated_amount").toString());
        assertEquals(200,runReview(cid).status);assertFalse(jobs.processNext("empty"));assertEquals(1,calls.get());
    }
    @Test void requestVisibilityUsesCurrentContractAccessAndCsrf()throws Exception {
        long cid=create(),id=queue(cid);var other=client();String token=login(other,"reviewer");
        assertEquals(404,call(other,token,"GET","/api/review-requests/"+id,null).status);
        assertEquals(401,call(client(),null,"GET","/api/review-requests/"+id,null).status);
        assertEquals(403,call("GET","/api/admin/model-status",null).status);
        var admin=client();String a=login(admin,"admin");
        assertEquals(200,call(admin,a,"GET","/api/admin/model-status",null).status);
        assertEquals(403,resolve(admin,"invalid",id,"failed").status);
        assertEquals(403,resolve(owner,csrf,id,"failed").status);
    }
    @Test void simultaneousWorkersCannotSendSameRequestTwice()throws Exception {
        long id=queue(create());delayMs=250;
        try(var executor=Executors.newFixedThreadPool(2)) {
            var other=anotherProcess();var start=new CountDownLatch(1);
            var one=executor.submit(()->{start.await();return jobs.processNext("one");});
            var two=executor.submit(()->{start.await();return other.processNext("two");});
            start.countDown();one.get(8,TimeUnit.SECONDS);two.get(8,TimeUnit.SECONDS);
        }
        assertEquals("SUCCEEDED",state(id));assertEquals(1,calls.get());assertEquals(1,db.count("SELECT COUNT(*) FROM review_attempts"));
    }
    @Test void concurrentClaimsForSameUserCannotExceedAmountBudget()throws Exception {
        long firstContract=create("虚".repeat(6000)),secondContract=create("拟".repeat(6000));
        long first=queue(firstContract);db.update("UPDATE review_requests SET user_id=1 WHERE id=?",first);
        long second=queue(secondContract);db.update("UPDATE review_requests SET user_id=2 WHERE id=?",first);
        var release=new CountDownLatch(1);gate.set(release);
        try(var executor=Executors.newSingleThreadExecutor()) {
            var pending=executor.submit(()->jobs.processNext("amount-first"));awaitCall();
            var reserved=new BigDecimal(cost(first,1).get("reserved_amount").toString());
            assertTrue(reserved.signum()>0);assertTrue(reserved.compareTo(new BigDecimal("0.15"))<0);
            assertFalse(anotherProcess().processNext("amount-second"));
            assertEquals("FAILED",state(second));assertEquals("MODEL_DAILY_AMOUNT_BUDGET",db.one("SELECT error_code FROM review_requests WHERE id=?",second).get("error_code"));
            assertEquals(1,calls.get());assertEquals(1,db.count("SELECT COUNT(*) FROM review_attempts"));assertEquals(1,db.count("SELECT COUNT(*) FROM model_cost_ledger"));
            release.countDown();pending.get(8,TimeUnit.SECONDS);assertEquals("SUCCEEDED",state(first));
        } finally {release.countDown();}
    }
    @Test void dailyQuotaFailureDoesNotLeaveQueueBlocked()throws Exception {
        db.update("INSERT INTO model_daily_usage(user_id,usage_date,attempts) VALUES(2,UTC_DATE(),20)");
        long cid=create(),id=queue(cid);jobs.processNext("quota");assertEquals("FAILED",state(id));assertEquals(0,calls.get());
        assertEquals(0,db.count("SELECT COUNT(*) FROM review_attempts"));
        db.update("UPDATE model_daily_usage SET attempts=0");long next=queue(create());jobs.processNext("next");assertEquals("SUCCEEDED",state(next));
    }
    @Test void tokenBudgetIncludesPromptAndRejectsBeforeSending()throws Exception {
        db.update("INSERT INTO model_daily_usage(user_id,usage_date,attempts,consumed_tokens) VALUES(2,UTC_DATE(),0,199000)");
        long id=queue(create());jobs.processNext("budget");assertEquals("FAILED",state(id));assertEquals(0,calls.get());
        assertEquals("MODEL_DAILY_TOKEN_BUDGET",db.one("SELECT error_code FROM review_requests WHERE id=?",id).get("error_code"));
        assertEquals(0,value(usage(),"reserved_tokens"));
    }
    @Test void changedConfigurationRequiresRenewedConsent()throws Exception {
        long cid=create(),id=queue(cid);db.update("UPDATE review_requests SET configuration_hash=? WHERE id=?","0".repeat(64),id);
        jobs.processNext("changed");assertEquals("FAILED",state(id));assertEquals(0,calls.get());
        assertEquals("MODEL_CONFIGURATION_CHANGED",db.one("SELECT error_code FROM review_requests WHERE id=?",id).get("error_code"));
        var retry=new HashMap<>(consent(cid));retry.put("retry_failed",true);
        assertEquals(202,call("POST","/api/contracts/"+cid+"/review",retry).status);jobs.processNext("confirmed");assertEquals("SUCCEEDED",state(id));
    }
    @Test void deactivatedOwnerIsNotSent()throws Exception {
        long id=queue(create());db.update("UPDATE users SET active=0 WHERE id=2");jobs.processNext("revoked");
        assertEquals("FAILED",db.one("SELECT status FROM review_requests WHERE id=?",id).get("status"));assertEquals(0,calls.get());
    }
    @Test void archivedQueueIsNotSent()throws Exception {
        long cid=create(),id=queue(cid);assertEquals(200,call("PATCH","/api/contracts/"+cid,Map.of("status","archived")).status);
        jobs.processNext("archived");assertEquals("FAILED",state(id));assertEquals(0,calls.get());
    }
    @Test void queuedSnapshotDoesNotOverwriteNewVersionOrHumanWorkflow()throws Exception {
        long cid=create(),original=version(cid),id=queue(cid);
        assertEquals(200,call("POST","/api/contracts/"+cid+"/versions",Map.of("content","另一个虚构版本")).status);
        jobs.processNext("snapshot");assertEquals("SUCCEEDED",state(id));
        assertEquals(original,detail(cid).path("reports").get(0).path("version_id").asLong());
        assertEquals("draft",detail(cid).path("contract").path("status").asText());
    }
    @Test void invalidOutputKeepsAttemptHistoryAndExplicitRetry()throws Exception {
        long cid=create(),id=queue(cid);invalidJson=true;jobs.processNext("bad-json");assertEquals("FAILED",state(id));
        assertEquals(0,detail(cid).path("reports").size());assertTrue(value(usage(),"uncertain_tokens")>0);
        assertEquals("UNRESOLVED",cost(id,1).get("status"));assertNull(cost(id,1).get("estimated_amount"));
        assertEquals(409,runReview(cid).status);invalidJson=false;
        var retry=new HashMap<>(consent(cid));retry.put("retry_failed",true);assertEquals(202,call("POST","/api/contracts/"+cid+"/review",retry).status);
        jobs.processNext("retry");assertEquals("SUCCEEDED",state(id));assertEquals(2,calls.get());
        assertEquals(2,db.count("SELECT COUNT(*) FROM review_attempts WHERE request_id=?",id));
        assertEquals(1,db.count("SELECT COUNT(DISTINCT invocation_id) FROM review_attempts WHERE request_id=? AND status='SUCCEEDED'",id));
        assertEquals("ESTIMATED",cost(id,2).get("status"));
    }
    @Test void timeoutNeedsAdminAcknowledgmentAndCannotFabricateReport()throws Exception {
        long cid=create(),id=queue(cid);delayMs=6000;jobs.processNext("timeout");assertEquals("UNCERTAIN",state(id));
        assertEquals(409,runReview(cid).status);assertEquals(409,call("DELETE","/api/contracts/"+cid,null).status);
        var admin=client();String token=login(admin,"admin");assertEquals(409,resolve(admin,token,id,"succeeded").status);
        assertEquals(400,call(admin,token,"POST","/api/review-requests/"+id+"/resolve",Map.of("resolution","failed","reason","核对")).status);
        long held=value(usage(),"uncertain_tokens");assertTrue(held>0);assertEquals(200,resolve(admin,token,id,"failed").status);
        assertEquals(held,value(usage(),"uncertain_tokens"));assertEquals(409,resolve(admin,token,id,"failed").status);
        assertEquals("UNRESOLVED",cost(id,1).get("status"));assertNull(cost(id,1).get("estimated_amount"));
        assertEquals(1,db.count("SELECT COUNT(*) FROM review_attempts WHERE status='UNCERTAIN' AND resolved_by IS NOT NULL"));
        assertEquals(0,detail(cid).path("reports").size());assertEquals(1,calls.get());
    }
    @Test void leaseRecoveryFencesLateResultAndSettlesOnlyOnce()throws Exception {
        long cid=create(),id=queue(cid);var release=new CountDownLatch(1);gate.set(release);
        try(var executor=Executors.newSingleThreadExecutor()) {
            var pending=executor.submit(()->jobs.processNext("old-worker"));awaitCall();
            long reserved=value(usage(),"reserved_tokens");assertTrue(reserved>4096);
            assertEquals("RESERVED",cost(id,1).get("status"));
            db.update("UPDATE review_requests SET lease_expires_at=UTC_TIMESTAMP()-INTERVAL 1 SECOND WHERE id=?",id);
            jobs.recoverExpiredLeases();jobs.recoverExpiredLeases();assertEquals("UNCERTAIN",state(id));
            assertEquals(reserved,value(usage(),"uncertain_tokens"));assertEquals(0,value(usage(),"reserved_tokens"));
            assertEquals("UNRESOLVED",cost(id,1).get("status"));assertNull(cost(id,1).get("estimated_amount"));
            var admin=client();String token=login(admin,"admin");assertEquals(200,resolve(admin,token,id,"failed").status);
            var retry=new HashMap<>(consent(cid));retry.put("retry_failed",true);
            assertEquals(202,call("POST","/api/contracts/"+cid+"/review",retry).status);
            jobs.processNext("new-worker");release.countDown();pending.get(8,TimeUnit.SECONDS);
            assertEquals("SUCCEEDED",state(id));assertEquals(1,detail(cid).path("reports").size());
            assertEquals(reserved,value(usage(),"uncertain_tokens"));assertEquals(30,value(usage(),"consumed_tokens"));assertEquals(0,value(usage(),"reserved_tokens"));
            assertEquals("ESTIMATED",cost(id,2).get("status"));assertEquals(2,db.count("SELECT COUNT(*) FROM model_cost_ledger"));
        } finally {release.countDown();}
    }
    @Test void settlementUsesOriginalUsageDayNotCurrentDate()throws Exception {
        long id=queue(create());var release=new CountDownLatch(1);gate.set(release);
        try(var executor=Executors.newSingleThreadExecutor()) {
            var pending=executor.submit(()->jobs.processNext("midnight"));awaitCall();
            db.update("UPDATE review_attempts SET usage_date=UTC_DATE()-INTERVAL 1 DAY WHERE request_id=?",id);
            db.update("UPDATE model_daily_usage SET usage_date=UTC_DATE()-INTERVAL 1 DAY WHERE user_id=2");
            db.update("UPDATE model_cost_ledger SET usage_date=UTC_DATE()-INTERVAL 1 DAY WHERE attempt_id=(SELECT id FROM review_attempts WHERE request_id=?)",id);
            release.countDown();pending.get(8,TimeUnit.SECONDS);
            assertEquals("SUCCEEDED",state(id));assertEquals(0,value(usage(),"reserved_tokens"));assertEquals(30,value(usage(),"consumed_tokens"));
            assertEquals(0,db.count("SELECT COUNT(*) FROM model_daily_usage WHERE usage_date=UTC_DATE()"));
            assertEquals("ESTIMATED",cost(id,1).get("status"));assertEquals(1,db.count("SELECT COUNT(*) FROM model_cost_ledger WHERE usage_date=UTC_DATE()-INTERVAL 1 DAY"));
        } finally {release.countDown();}
    }
    @Test void adminStatusIsReadOnlyAndDoesNotExposeSecretsOrBody()throws Exception {
        long id=queue(create("不能出现在管理状态中的虚构正文"));var admin=client();String token=login(admin,"admin");
        var r=call(admin,token,"GET","/api/admin/model-status",null);assertEquals(200,r.status);
        assertFalse(r.raw.contains("test-key-not-real"));assertFalse(r.raw.contains("不能出现在管理状态中的虚构正文"));assertFalse(r.raw.contains("chat/completions"));
        assertEquals("QUEUED",state(id));assertEquals(0,calls.get());
    }
    JsonNode operations()throws Exception {
        var admin=client();String token=login(admin,"admin");
        var result=call(admin,token,"GET","/api/admin/model-status",null);
        assertEquals(200,result.status,result.raw);return result.json.path("operations");
    }
    boolean hasAlert(JsonNode ops,String code) {
        for(var alert:ops.path("alerts"))if(code.equals(alert.path("code").asText()))return true;
        return false;
    }
    @Test void queueAndMissingWorkerAlertsAreReadOnly()throws Exception {
        long id=queue(create());
        db.update("UPDATE review_requests SET queued_at=UTC_TIMESTAMP()-INTERVAL 61 SECOND WHERE id=?",id);
        var ops=operations();assertTrue(hasAlert(ops,"NO_LIVE_WORKER"));assertTrue(hasAlert(ops,"QUEUE_BACKLOG"));
        assertEquals("critical",ops.path("health").asText());assertEquals(1,ops.path("metrics").path("queued").asInt());
        assertEquals("QUEUED",state(id));assertEquals(0,calls.get());
        assertEquals(403,call("GET","/api/admin/model-status",null).status);
    }
    @Test void workerHeartbeatExpiresAndRecoveryRetainsSafeErrorCode()throws Exception {
        var monitor=context.getBean(ReviewOperations.class);
        monitor.heartbeat("test-worker",1,2,true,0,null,null);
        var ops=operations();assertEquals(1,ops.path("metrics").path("live_workers").asInt());
        assertFalse(hasAlert(ops,"NO_LIVE_WORKER"));
        db.update("UPDATE review_worker_health SET last_seen_at=UTC_TIMESTAMP()-INTERVAL 31 SECOND,last_success_at=UTC_TIMESTAMP()-INTERVAL 31 SECOND");
        assertEquals("STALE",operations().path("workers").get(0).path("health").asText());
        monitor.heartbeat("test-worker",0,2,false,2,"WORKER_TICK_FAILED",Db.now());
        assertTrue(hasAlert(operations(),"WORKER_UNHEALTHY"));
        monitor.heartbeat("test-worker",0,2,true,0,"WORKER_TICK_FAILED",Db.now());
        ops=operations();assertEquals(1,ops.path("metrics").path("live_workers").asInt());
        assertFalse(hasAlert(ops,"WORKER_UNHEALTHY"));assertTrue(hasAlert(ops,"RECENT_WORKER_ERRORS"));
        assertEquals(1,db.count("SELECT COUNT(*) FROM review_worker_health"));
        assertThrows(IllegalArgumentException.class,()->monitor.heartbeat("test-worker",0,2,false,1,"secret response",Db.now()));
    }
    @Test void expiredLeaseAlertsDoNotRecoverOrSettleDuringRead()throws Exception {
        long id=queue(create());
        db.update("UPDATE review_requests SET status='RUNNING',lease_expires_at=UTC_TIMESTAMP()-INTERVAL 1 SECOND WHERE id=?",id);
        var ops=operations();assertTrue(hasAlert(ops,"LEASE_EXPIRED"));assertEquals("RUNNING",state(id));
        jobs.recoverExpiredLeases();ops=operations();assertFalse(hasAlert(ops,"LEASE_EXPIRED"));
        assertTrue(hasAlert(ops,"UNCERTAIN_REQUESTS"));assertEquals(0,calls.get());
    }
    @Test void recentFailuresUseAttemptTimeWindow()throws Exception {
        long cid=create(),id=queue(cid);invalidJson=true;jobs.processNext("failure-alert");
        for(int i=0;i<2;i++){
            var retry=new HashMap<>(consent(cid));retry.put("retry_failed",true);
            var result=call("POST","/api/contracts/"+cid+"/review",retry);
            assertEquals(202,result.status,result.raw);jobs.processNext("failure-alert");
        }
        assertEquals(3,calls.get());
        assertTrue(hasAlert(operations(),"RECENT_FAILURES"));
        db.update("UPDATE review_attempts SET finished_at=UTC_TIMESTAMP()-INTERVAL 16 MINUTE");
        assertFalse(hasAlert(operations(),"RECENT_FAILURES"));
    }
    @Test void missingUsageKeepsConservativeReservation()throws Exception {
        long id=queue(create());omitUsage=true;jobs.processNext("usage-missing");
        assertEquals("SUCCEEDED",state(id));assertEquals(0,value(usage(),"reserved_tokens"));
        assertEquals(0,value(usage(),"consumed_tokens"));assertTrue(value(usage(),"uncertain_tokens")>4096);
        var ledger=cost(id,1);assertEquals("UNRESOLVED",ledger.get("status"));assertNull(ledger.get("estimated_amount"));
        assertTrue(new BigDecimal(ledger.get("reserved_amount").toString()).signum()>0);
    }
    @Test void simultaneousSubmissionsForOneUserOnlyQueueOne()throws Exception {
        long first=create(),second=create();var one=consent(first);var two=consent(second);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var start=new CountDownLatch(1);
            var a=pool.submit(()->{start.await();return call("POST","/api/contracts/"+first+"/review",one);});
            var b=pool.submit(()->{start.await();return call("POST","/api/contracts/"+second+"/review",two);});start.countDown();
            assertEquals(Set.of(202,429),Set.of(a.get().status,b.get().status));
        }
        assertEquals(1,db.count("SELECT COUNT(*) FROM review_requests WHERE status='QUEUED'"));assertEquals(0,calls.get());
    }
    @Test void ownershipRevocationBlocksStatusAndDispatch()throws Exception {
        long cid=create(),id=queue(cid);db.update("UPDATE contracts SET owner_id=1 WHERE id=?",cid);
        assertEquals(404,call("GET","/api/review-requests/"+id,null).status);
        jobs.processNext("revoked-contract");assertEquals("FAILED",db.one("SELECT status FROM review_requests WHERE id=?",id).get("status"));assertEquals(0,calls.get());
    }
    @Test void globalConcurrencyCapAppliesAcrossIndependentServiceInstances()throws Exception {
        long first=queue(create());
        var admin=client();String token=login(admin,"admin");
        var created=call(admin,token,"POST","/api/contracts",Map.of("title","虚构管理员合同","category","网站开发","content","虚构正文"));
        long cid=created.json.path("id").asLong();long vid=db.count("SELECT id FROM versions WHERE contract_id=?",cid);
        assertEquals(202,call(admin,token,"POST","/api/contracts/"+cid+"/review",Map.of("version_id",vid,"external_processing_consent",true)).status);
        assertEquals(200,call(admin,token,"POST","/api/users",Map.of("name","队列测试","username","queue_user","password","Demo2026!!","role","member")).status);
        var third=client();String thirdToken=login(third,"queue_user");
        var thirdContract=call(third,thirdToken,"POST","/api/contracts",Map.of("title","第三份虚构合同","category","网站开发","content","虚构正文"));
        long thirdCid=thirdContract.json.path("id").asLong();long thirdVid=db.count("SELECT id FROM versions WHERE contract_id=?",thirdCid);
        assertEquals(202,call(third,thirdToken,"POST","/api/contracts/"+thirdCid+"/review",Map.of("version_id",thirdVid,"external_processing_consent",true)).status);
        var releaseOne=new CountDownLatch(1);var releaseTwo=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            gate.set(releaseOne);var a=pool.submit(()->jobs.processNext("instance-a"));awaitCall();
            gate.set(releaseTwo);var secondService=anotherProcess();var b=pool.submit(()->secondService.processNext("instance-b"));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(calls.get()<2&&System.nanoTime()<deadline)Thread.sleep(10);
            assertEquals(2,calls.get());assertFalse(anotherProcess().processNext("instance-c"));
            assertEquals(2,db.count("SELECT COUNT(*) FROM review_requests WHERE status='RUNNING'"));
            releaseOne.countDown();releaseTwo.countDown();a.get(8,TimeUnit.SECONDS);b.get(8,TimeUnit.SECONDS);
            assertTrue(jobs.processNext("remaining"));assertEquals(3,calls.get());assertEquals("SUCCEEDED",state(first));
        } finally {releaseOne.countDown();releaseTwo.countDown();}
    }
}
