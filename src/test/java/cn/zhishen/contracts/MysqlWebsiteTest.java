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
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"review.async-enabled=false","review.worker-enabled=false","review.provider=mock","app.demo.enabled=true","app.demo.password=Demo2026!!"})
class MysqlWebsiteTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        String url=System.getenv("TEST_DB_URL");
        if(url==null||!url.matches("jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/zhishen_test(?:\\?.*)?"))throw new IllegalStateException("TEST_DB_URL must point to local zhishen_test; refusing to reset any other schema");
        r.add("spring.datasource.url",()->url);
    }
    @LocalServerPort int port;
    @Autowired Db db;@Autowired DemoInitializer seed;@Autowired ObjectMapper mapper;@Autowired ReviewService review;
    @Autowired ContractService contracts;@Autowired org.springframework.transaction.PlatformTransactionManager manager;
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
    @Test void loginCookieAndBootstrap()throws Exception {var c=client();var r=call(c,null,"POST","/api/login",Map.of("username","demo","password","Demo2026!!"));assertTrue(r.headers.firstValue("set-cookie").orElse("").contains("HttpOnly"));assertTrue(r.headers.firstValue("set-cookie").orElse("").contains("SameSite=Strict"));var b=call("GET","/api/bootstrap",null);assertEquals(4,b.json.path("contracts").size());assertEquals(3,b.json.path("reports").size());assertFalse(b.raw.contains("password"));}
    @Test void unauthenticatedAndCsrfAreRejected()throws Exception {assertEquals(401,call(client(),null,"GET","/api/bootstrap",null).status);assertEquals(403,call(owner,null,"POST","/api/projects",Map.of("name","test")).status);}
    @Test void hostileOriginIsRejected()throws Exception {assertEquals(403,raw(owner,"GET","/api/bootstrap",null,Map.of("Origin","https://evil.example")).status);}
    @Test void staticHeadersAndPathWhitelist()throws Exception {var r=raw(client(),"GET","/",null,Map.of());assertEquals(200,r.status);assertTrue(r.headers.firstValue("content-security-policy").orElse("").contains("script-src 'self'"));assertEquals(404,raw(client(),"GET","/application.yml",null,Map.of()).status);}
    @Test void invalidJsonTypesDuplicatesAndSize()throws Exception {for(String body:List.of("[]","{broken","{\"a\":1,\"a\":2}","{} {}"))assertEquals(400,raw(client(),"POST","/api/login",body,Map.of("Content-Type","application/json")).status);assertEquals(415,raw(client(),"POST","/api/login","{}",Map.of("Content-Type","text/plain")).status);assertEquals(413,raw(client(),"POST","/api/login","x".repeat(65537),Map.of("Content-Type","application/json")).status);}
    @Test void membersCannotUseAdminRoutes()throws Exception {assertEquals(403,call("GET","/api/users",null).status);assertEquals(403,call("GET","/api/audit",null).status);}
    @Test void reviewerIsObjectScoped()throws Exception {var c=client();String s=login(c,"reviewer");var b=call(c,s,"GET","/api/bootstrap",null);assertEquals(1,b.json.path("contracts").size());assertEquals(404,call(c,s,"GET","/api/contracts/3",null).status);assertEquals(403,call(c,s,"POST","/api/contracts",Map.of()).status);assertEquals(404,call(c,s,"DELETE","/api/contracts/1",null).status);}
    @Test void projectCrudAndOwnership()throws Exception {long pid=call("POST","/api/projects",Map.of("name","测试项目")).json.path("id").asLong();assertEquals(200,call("PATCH","/api/projects/"+pid,Map.of("name","修改项目","description","说明")).status);var r=client();String s=login(r,"reviewer");assertEquals(404,call(r,s,"DELETE","/api/projects/"+pid,null).status);assertEquals(200,call("DELETE","/api/projects/"+pid,null).status);assertEquals(409,call("DELETE","/api/projects/1",null).status);}
    @Test void metadataKeepsVersionAndReports()throws Exception {long cid=create();call("POST","/api/contracts/"+cid+"/review",Map.of());var before=detail(cid);var d=new HashMap<String,Object>(Map.of("title","新标题","category","其他","counterparty","虚构方"));d.put("project_id",null);assertEquals(200,call("PATCH","/api/contracts/"+cid+"/metadata",d).status);var after=detail(cid);assertEquals(before.path("versions"),after.path("versions"));assertEquals(before.path("reports"),after.path("reports"));assertEquals("新标题",after.path("contract").path("title").asText());}
    @Test void allEightReportsMatchJavaFixtures()throws Exception {for(String sid:review.samples.keySet()){long cid=create(review.sampleContent(sid));assertEquals(200,call("POST","/api/contracts/"+cid+"/review",Map.of()).status);assertEquals(sid,detail(cid).path("reports").get(0).path("sample_id").asText());}}
    @Test void unknownContentRollsBackWithoutReport()throws Exception {long cid=create("任意虚构正文");var r=call("POST","/api/contracts/"+cid+"/review",Map.of());assertEquals(422,r.status);assertEquals("MOCK_SAMPLE_UNAVAILABLE",r.json.path("error").path("code").asText());assertEquals(0,detail(cid).path("reports").size());assertEquals("draft",detail(cid).path("contract").path("status").asText());}
    @Test void concurrentReviewIsIdempotent()throws Exception {
        long cid=create();
        try(var executor=Executors.newFixedThreadPool(2)) {
            Callable<Result> job=()->call("POST","/api/contracts/"+cid+"/review",Map.of());
            var jobs=executor.invokeAll(List.of(job,job));var a=jobs.get(0).get();var b=jobs.get(1).get();
            assertTrue(a.status==200 || b.status==200);
            for(var result:List.of(a,b)) {
                assertTrue(result.status==200 || result.status==409,result.raw);
                if(result.status==409)assertTrue(Set.of("REVIEW_QUEUED","REVIEW_RUNNING").contains(result.json.path("error").path("code").asText()));
            }
            var again=job.call();assertEquals(200,again.status);assertTrue(again.json.path("reused").asBoolean());
        }
        assertEquals(1,detail(cid).path("reports").size());
        assertEquals(1,db.count("SELECT attempt_count FROM review_requests WHERE contract_id=?",cid));
    }
    @Test void exportsRequireContractPermission()throws Exception {var c=client();String s=login(c,"reviewer");assertEquals(404,call(c,s,"GET","/api/reports/2/export",null).status);assertTrue(call("GET","/api/reports/2/export?format=md",null).raw.contains("非法律意见"));assertEquals("mock",call("GET","/api/reports/2/export",null).json.path("mode").asText());}
    @Test void versionsPreserveHistoricalReportAndRejectDuplicate()throws Exception {long cid=create();call("POST","/api/contracts/"+cid+"/review",Map.of());assertEquals(409,call("POST","/api/contracts/"+cid+"/versions",Map.of("content",review.sampleContent("A"))).status);assertEquals(200,call("POST","/api/contracts/"+cid+"/versions",Map.of("content",review.sampleContent("F"))).status);assertEquals(2,detail(cid).path("versions").size());assertEquals(1,detail(cid).path("reports").size());}
    @Test void pendingReviewLocksVersionMetadataArchiveAndDelete()throws Exception {assertEquals(409,call("POST","/api/contracts/1/versions",Map.of("content",review.sampleContent("F"))).status);assertEquals(409,call("PATCH","/api/contracts/1/metadata",Map.of()).status);assertEquals(409,call("PATCH","/api/contracts/1",Map.of("status","archived")).status);assertEquals(409,call("DELETE","/api/contracts/1",null).status);}
    @Test void ownerCannotApproveAndReviewerCompletionNotifies()throws Exception {assertEquals(404,call("PATCH","/api/tasks/1",Map.of("status","approved","decision","自行通过")).status);var c=client();String s=login(c,"reviewer");assertEquals(200,call(c,s,"PATCH","/api/tasks/1",Map.of("status","approved","decision","虚构核对完成")).status);assertEquals("approved",detail(1).path("contract").path("status").asText());assertTrue(call("GET","/api/bootstrap",null).raw.contains("人工复核完成"));assertEquals(404,call(c,s,"PATCH","/api/tasks/1",Map.of("status","approved","decision","重复")).status);}
    @Test void taskDueDateAndAssigneeValidation()throws Exception {long cid=create();for(var d:List.of(Map.of("title","复核","assignee_id",3,"due_date","2020-01-01"),Map.of("title","复核","assignee_id",2,"due_date","2099-01-01")))assertEquals(400,call("POST","/api/contracts/"+cid+"/tasks",d).status);assertEquals(200,call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","复核","assignee_id",3,"due_date",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString())).status);}
    @Test void returnedTaskRequiresNewVersionBeforeResubmission()throws Exception {var c=client();String s=login(c,"reviewer");assertEquals(200,call(c,s,"PATCH","/api/tasks/1",Map.of("status","changes_requested","decision","请修改虚构样例")).status);assertEquals(200,call("POST","/api/contracts/1/versions",Map.of("content",review.sampleContent("F"))).status);assertEquals(200,call("POST","/api/contracts/1/tasks",Map.of("title","再次复核","assignee_id",3,"due_date","2099-01-01")).status);}
    @Test void mockReportNeverOverridesHumanWorkflow()throws Exception {var r=call("POST","/api/contracts/1/review",Map.of());assertEquals(200,r.status);assertEquals("in_review",detail(1).path("contract").path("status").asText());}
    @Test void archiveRestoreAndCascadeDelete()throws Exception {long cid=create();call("POST","/api/contracts/"+cid+"/review",Map.of());call("POST","/api/contracts/"+cid+"/comments",Map.of("content","测试评论"));assertEquals(200,call("PATCH","/api/contracts/"+cid,Map.of("status","archived")).status);assertEquals(409,call("POST","/api/contracts/"+cid+"/review",Map.of()).status);assertEquals(200,call("PATCH","/api/contracts/"+cid,Map.of("status","draft")).status);assertEquals(200,call("DELETE","/api/contracts/"+cid,null).status);for(String t:List.of("versions","reports","comments","notifications"))assertEquals(0,db.count("SELECT COUNT(*) FROM "+t+" WHERE contract_id=?",cid));}
    @Test void commentsAndMessagesAreScoped()throws Exception {var c=client();String s=login(c,"reviewer");assertEquals(200,call(c,s,"POST","/api/contracts/1/comments",Map.of("content","<script>虚构文本</script>")).status);assertEquals(404,call(c,s,"POST","/api/contracts/3/comments",Map.of("content","越权")).status);call("POST","/api/notifications/read",Map.of());assertEquals(1,db.count("SELECT COUNT(*) FROM notifications WHERE user_id=3 AND is_read=0"));}
    @Test void favoritesArePerUserAndIdempotent()throws Exception {for(int i=0;i<2;i++)assertEquals(200,call("POST","/api/favorites",Map.of("sample_id","A","favorite",true)).status);assertEquals(1,db.count("SELECT COUNT(*) FROM favorites WHERE user_id=2"));assertEquals(0,db.count("SELECT COUNT(*) FROM favorites WHERE user_id=3"));}
    @Test void passwordRevokesAllSessions()throws Exception {var other=client();login(other,"demo");assertEquals(200,call("POST","/api/password",Map.of("old_password","Demo2026!!","new_password","Changed2026!")).status);assertEquals(401,call("GET","/api/me",null).status);assertEquals(401,call(other,null,"GET","/api/me",null).status);}
    @Test void expiryAndLogoutInvalidateSession()throws Exception {assertEquals(200,call("POST","/api/logout",Map.of()).status);assertEquals(401,call("GET","/api/me",null).status);csrf=login(owner,"demo");db.update("UPDATE sessions SET expires=0");assertEquals(401,call("GET","/api/me",null).status);}
    @Test void adminCreatesAndDisablesMember()throws Exception {var a=client();String s=login(a,"admin");var r=call(a,s,"POST","/api/users",Map.of("username","new_member","name","新用户","role","member","password","Demo2026!!"));assertEquals(200,r.status);long uid=r.json.path("id").asLong();var member=client();login(member,"new_member");assertEquals(200,call(a,s,"PATCH","/api/users/"+uid,Map.of("active",false)).status);assertEquals(401,call(member,null,"GET","/api/me",null).status);assertEquals(409,call(a,s,"PATCH","/api/users/3",Map.of("active",false)).status);}
    @Test void auditOmitsSensitiveBodyAndPassword()throws Exception {create("敏感虚构正文不应出现在日志中");var a=client();String s=login(a,"admin");var r=call(a,s,"GET","/api/audit",null);assertEquals(200,r.status);assertFalse(r.raw.contains("敏感虚构正文"));assertFalse(r.raw.contains("Demo2026!!"));}
    @Test void adminCreatedTaskVisibleToOwner()throws Exception {long cid=create();var a=client();String s=login(a,"admin");assertEquals(200,call(a,s,"POST","/api/contracts/"+cid+"/tasks",Map.of("title","管理员提交","assignee_id",3,"due_date","2099-01-01")).status);assertTrue(call("GET","/api/bootstrap",null).raw.contains("管理员提交"));}
    @Test void invalidInputCannotWriteData()throws Exception {for(Object body:List.of("x".repeat(6001),"x\n".repeat(121))){var r=call("POST","/api/contracts",Map.of("title","错误","category","网站开发","content",body));assertEquals(400,r.status);}assertEquals(400,raw(owner,"POST","/api/contracts","{\"title\":\"invalid\",\"category\":\"网站开发\",\"content\":\"\\ud800\"}",Map.of("Content-Type","application/json","X-CSRF-Token",csrf)).status);assertEquals(4,db.count("SELECT COUNT(*) FROM contracts"));}

    void grant(long cid,String username)throws Exception {
        var r=call("POST","/api/contracts/"+cid+"/members",Map.of("username",username,"role","viewer"));assertEquals(200,r.status,r.raw);
    }
    boolean hasId(JsonNode rows,String field,long id){for(var row:rows)if(row.path(field).asLong()==id)return true;return false;}
    @Test void explicitMemberReadsCommentsAndExportsButCannotMutateOrReshare()throws Exception {
        long cid=create();call("POST","/api/contracts/"+cid+"/review",Map.of());grant(cid,"reviewer");
        var c=client();String s=login(c,"reviewer");String path="/api/contracts/"+cid;
        var detail=call(c,s,"GET",path,null);assertEquals(200,detail.status);long rid=detail.json.path("reports").get(0).path("id").asLong();
        assertEquals(200,call(c,s,"GET","/api/reports/"+rid+"/export",null).status);
        assertEquals(200,call(c,s,"POST",path+"/comments",Map.of("content","显式成员评论")).status);
        for(String action:List.of("versions","tasks","review","members"))assertEquals(404,call(c,s,"POST",path+"/"+action,Map.of()).status,action);
        assertEquals(404,call(c,s,"GET",path+"/members",null).status);
        assertEquals(404,call(c,s,"DELETE",path+"/members/3",null).status);
        assertEquals(404,call(c,s,"PATCH",path+"/metadata",Map.of()).status);
        assertEquals(404,call(c,s,"PATCH",path,Map.of("status","archived")).status);
        assertEquals(404,call(c,s,"DELETE",path,null).status);
    }
    @Test void revocationClosesAllReadPathsWithoutErasingHistory()throws Exception {
        long cid=create();call("POST","/api/contracts/"+cid+"/review",Map.of());grant(cid,"reviewer");
        var d=detail(cid);long rid=d.path("reports").get(0).path("id").asLong(),qid=d.path("review_requests").get(0).path("id").asLong();
        var c=client();String s=login(c,"reviewer");String path="/api/contracts/"+cid;
        assertEquals(200,call(c,s,"GET","/api/review-requests/"+qid,null).status);
        assertTrue(hasId(call(c,s,"GET","/api/bootstrap",null).json.path("notifications"),"contract_id",cid));
        assertEquals(200,call("DELETE",path+"/members/3",null).status);
        for(String url:List.of(path,"/api/reports/"+rid+"/export","/api/reports/"+rid+"/export?format=md","/api/review-requests/"+qid))assertEquals(404,call(c,s,"GET",url,null).status,url);
        assertEquals(404,call(c,s,"POST",path+"/comments",Map.of("content","撤权后评论")).status);
        var b=call(c,s,"GET","/api/bootstrap",null).json;
        assertFalse(hasId(b.path("contracts"),"id",cid));for(String key:List.of("reports","tasks","notifications"))assertFalse(hasId(b.path(key),"contract_id",cid),key);
        assertEquals(1,db.count("SELECT COUNT(*) FROM reports WHERE contract_id=?",cid));
        assertEquals(0,db.count("SELECT COUNT(*) FROM comments WHERE contract_id=?",cid));
        assertEquals(1,db.count("SELECT COUNT(*) FROM contract_members WHERE contract_id=? AND active=0 AND revoked_by=2 AND revoked_at IS NOT NULL",cid));
    }
    @Test void completedTaskNeverGrantsHistoricalAccess()throws Exception {
        var c=client();String s=login(c,"reviewer");
        assertEquals(200,call(c,s,"PATCH","/api/tasks/1",Map.of("status","approved","decision","完成临时复核")).status);
        assertEquals(404,call(c,s,"GET","/api/contracts/1",null).status);
        var b=call(c,s,"GET","/api/bootstrap",null).json;
        assertFalse(hasId(b.path("contracts"),"id",1));for(String key:List.of("tasks","reports","notifications"))assertFalse(hasId(b.path(key),"contract_id",1),key);
        assertEquals(1,db.count("SELECT COUNT(*) FROM tasks WHERE id=1 AND status='approved'"));
    }
    @Test void pendingReviewPreventsRevocationAndExplicitGrantSurvivesCompletion()throws Exception {
        grant(1,"reviewer");assertEquals(409,call("DELETE","/api/contracts/1/members/3",null).status);
        assertEquals(1,db.count("SELECT active FROM contract_members WHERE contract_id=1 AND user_id=3"));
        var c=client();String s=login(c,"reviewer");
        assertEquals(200,call(c,s,"PATCH","/api/tasks/1",Map.of("status","changes_requested","decision","请修改")).status);
        assertEquals(200,call(c,s,"GET","/api/contracts/1",null).status);
        assertTrue(hasId(call(c,s,"GET","/api/bootstrap",null).json.path("tasks"),"id",1));
        assertEquals(200,call("DELETE","/api/contracts/1/members/3",null).status);
        assertEquals(404,call(c,s,"GET","/api/contracts/1",null).status);
        assertFalse(hasId(call(c,s,"GET","/api/bootstrap",null).json.path("tasks"),"id",1));
    }
    @Test void temporaryAssigneeCannotBeSilentlyRevoked()throws Exception {
        assertEquals(409,call("DELETE","/api/contracts/1/members/3",null).status);
        assertEquals(0,db.count("SELECT COUNT(*) FROM contract_members"));
    }
    @Test void grantRevokeAreIdempotentAndRegrantIsAudited()throws Exception {
        long cid=create();grant(cid,"reviewer");grant(cid,"reviewer");
        for(int i=0;i<2;i++)assertEquals(200,call("DELETE","/api/contracts/"+cid+"/members/3",null).status);
        grant(cid,"reviewer");
        assertEquals(1,db.count("SELECT COUNT(*) FROM contract_members WHERE contract_id=? AND active=1 AND revoked_at IS NULL",cid));
        assertEquals(2,db.count("SELECT COUNT(*) FROM audit WHERE action='授权合同成员' AND target=?",cid+":3"));
        assertEquals(1,db.count("SELECT COUNT(*) FROM audit WHERE action='撤销合同成员' AND target=?",cid+":3"));
        var c=client();String s=login(c,"reviewer");assertEquals(200,call(c,s,"GET","/api/contracts/"+cid,null).status);
    }
    @Test void membershipValidationCsrfAndPrivilegedRoles()throws Exception {
        long cid=create();String path="/api/contracts/"+cid+"/members";
        assertEquals(403,call(owner,null,"POST",path,Map.of("username","reviewer")).status);
        assertEquals(403,call(owner,null,"DELETE",path+"/3",null).status);
        for(String username:List.of("missing","demo","admin"))assertEquals(400,call("POST",path,Map.of("username",username)).status);
        assertEquals(400,call("POST",path,Map.of("username","reviewer","role","editor")).status);
        assertEquals(400,call("DELETE",path+"/2",null).status);assertEquals(400,call("DELETE",path+"/1",null).status);
        db.update("UPDATE users SET active=0 WHERE id=3");assertEquals(400,call("POST",path,Map.of("username","reviewer")).status);
        assertEquals(0,db.count("SELECT COUNT(*) FROM contract_members"));
    }
    @Test void adminMayManageButUnrelatedOwnerCannot()throws Exception {
        long cid=create();var a=client();String s=login(a,"admin");
        assertEquals(200,call(a,s,"POST","/api/contracts/"+cid+"/members",Map.of("username","reviewer")).status);
        var r=call(a,s,"POST","/api/users",Map.of("username","outsider","name","其他负责人","role","member","password","Demo2026!!"));assertEquals(200,r.status);
        var outsider=client();String os=login(outsider,"outsider");
        for(String method:List.of("GET","POST"))assertEquals(404,call(outsider,os,method,"/api/contracts/"+cid+"/members",method.equals("POST")?Map.of("username","outsider"):null).status);
        assertEquals(200,call(a,s,"DELETE","/api/contracts/"+cid+"/members/3",null).status);
        assertEquals(200,call(a,s,"GET","/api/contracts/"+cid,null).status);assertEquals(200,call("GET","/api/contracts/"+cid,null).status);
    }
    @Test void ordinaryUserCanBeSharedWithoutDirectoryExposureAndMembershipCascades()throws Exception {
        long cid=create();var a=client();String s=login(a,"admin");
        long uid=call(a,s,"POST","/api/users",Map.of("username","collaborator","name","协作者","role","member","password","Demo2026!!")).json.path("id").asLong();
        assertFalse(hasId(call("GET","/api/bootstrap",null).json.path("users"),"id",uid));grant(cid,"collaborator");
        var c=client();String cs=login(c,"collaborator");assertEquals(200,call(c,cs,"GET","/api/contracts/"+cid,null).status);
        assertEquals(0,call(c,cs,"GET","/api/bootstrap",null).json.path("projects").size());
        assertEquals(200,call("DELETE","/api/contracts/"+cid,null).status);assertEquals(0,db.count("SELECT COUNT(*) FROM contract_members WHERE contract_id=?",cid));
    }

    @Test void revocationWinsAgainstEarlierRepeatableReadSnapshot()throws Exception {
        long cid=create();grant(cid,"reviewer");var user=db.one("SELECT id,role FROM users WHERE id=3");
        var snapshotReady=new CountDownLatch(1);var revoked=new CountDownLatch(1);
        try(var executor=Executors.newSingleThreadExecutor()) {
            var result=executor.submit(()->new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
                assertEquals(1,db.count("SELECT active FROM contract_members WHERE contract_id=? AND user_id=3",cid));
                snapshotReady.countDown();
                try {if(!revoked.await(10,TimeUnit.SECONDS))throw new IllegalStateException("revoke timeout");}
                catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalStateException(ex);}
                var error=assertThrows(ApiException.class,()->contracts.action(user,cid,"comments",Map.of("content","旧快照不得写入")));
                return error.status;
            }));
            try {assertTrue(snapshotReady.await(10,TimeUnit.SECONDS));assertEquals(200,call("DELETE","/api/contracts/"+cid+"/members/3",null).status);}
            finally {revoked.countDown();}
            assertEquals(404,result.get(15,TimeUnit.SECONDS));
        }
        assertEquals(0,db.count("SELECT COUNT(*) FROM comments WHERE contract_id=?",cid));
    }
    @Test void databasePaginationFiltersAndRejectsUnsafeSort()throws Exception {
        for(int i=0;i<12;i++)create();
        var page=call("GET","/api/lists/contracts?page=2&size=5&sort=title&direction=asc",null);
        assertEquals(200,page.status,page.raw);assertEquals(5,page.json.path("items").size());assertEquals(2,page.json.path("page").asInt());
        assertEquals(400,call("GET","/api/lists/contracts?sort=title%3BDROP",null).status);
        assertEquals(400,call("GET","/api/lists/contracts?size=10000",null).status);
        assertEquals(400,call("GET","/api/lists/contracts?page=1&page=2",null).status);
        assertEquals(0,call("GET","/api/lists/contracts?q=%25",null).json.path("total").asInt());
        var r=client();String token=login(r,"reviewer");
        assertEquals(1,call(r,token,"GET","/api/lists/contracts?size=5",null).json.path("total").asInt());
    }
    @Test void expirationIsEnforcedForDetailListsAndComments()throws Exception {
        long cid=create();var r=client();String token=login(r,"reviewer");
        assertEquals(200,call("POST","/api/contracts/"+cid+"/members",Map.of("username","reviewer","expires_at",Instant.now().plusSeconds(3600).toString())).status);
        assertEquals(200,call(r,token,"GET","/api/contracts/"+cid,null).status);
        db.update("UPDATE contract_members SET expires_at=UTC_TIMESTAMP()-INTERVAL 1 SECOND WHERE contract_id=?",cid);
        assertEquals(404,call(r,token,"GET","/api/contracts/"+cid,null).status);
        assertEquals(404,call(r,token,"POST","/api/contracts/"+cid+"/comments",Map.of("content","no access")).status);
        assertEquals(1,call(r,token,"GET","/api/lists/contracts",null).json.path("total").asInt());
        assertEquals(400,call("POST","/api/contracts/"+cid+"/members",Map.of("username","reviewer","expires_at","2000-01-01T00:00:00Z")).status);
    }
    @Test void bulkGrantsAreAtomicAndCanExtendExpiry()throws Exception {
        long cid=create();
        assertEquals(400,call("POST","/api/contracts/"+cid+"/members/batch",Map.of("usernames",List.of("reviewer","not-a-user"))).status);
        assertEquals(0,db.count("SELECT COUNT(*) FROM contract_members WHERE contract_id=?",cid));
        assertEquals(400,call("POST","/api/contracts/"+cid+"/members/batch",Map.of("usernames",List.of("reviewer","reviewer"))).status);
        assertEquals(200,call("POST","/api/contracts/"+cid+"/members/batch",Map.of("usernames",List.of("reviewer"),"expires_at",Instant.now().plusSeconds(3600).toString())).status);
        assertEquals(200,call("POST","/api/contracts/"+cid+"/members",Map.of("username","reviewer")).status);
        assertNull(db.one("SELECT expires_at FROM contract_members WHERE contract_id=?",cid).get("expires_at"));
    }
    @Test void taskCancelRestoresStateAndAllowsResubmission()throws Exception {
        long cid=create();call("POST","/api/contracts/"+cid+"/review",Map.of());
        long rid=db.count("SELECT id FROM users WHERE username='reviewer'");
        var payload=Map.of("title","Review","assignee_id",rid,"due_date",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());
        assertEquals(200,call("POST","/api/contracts/"+cid+"/tasks",payload).status);
        long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        var r=client();String token=login(r,"reviewer");
        assertEquals(404,call(r,token,"POST","/api/tasks/"+tid+"/cancel",Map.of("reason","not owner")).status);
        assertEquals(200,call("POST","/api/tasks/"+tid+"/cancel",Map.of("reason","Cancelled for demo")).status);
        assertEquals("reviewed",detail(cid).path("contract").path("status").asText());
        assertEquals(404,call(r,token,"GET","/api/contracts/"+cid,null).status);
        assertEquals(409,call("POST","/api/tasks/"+tid+"/cancel",Map.of("reason","repeat")).status);
        assertEquals(200,call("POST","/api/contracts/"+cid+"/tasks",payload).status);
        assertEquals(2,db.count("SELECT COUNT(*) FROM tasks WHERE contract_id=?",cid));
    }
    @Test void taskReassignRevokesOldTemporaryAccess()throws Exception {
        long cid=create();long rid=db.count("SELECT id FROM users WHERE username='reviewer'");long aid=db.count("SELECT id FROM users WHERE username='admin'");
        call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","Review","assignee_id",rid,"due_date",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()));
        long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);var r=client();String token=login(r,"reviewer");
        assertEquals(200,call("POST","/api/tasks/"+tid+"/reassign",Map.of("assignee_id",aid,"reason","handover")).status);
        assertEquals(404,call(r,token,"GET","/api/contracts/"+cid,null).status);
        assertEquals(404,call(r,token,"PATCH","/api/tasks/"+tid,Map.of("status","approved","decision","old user")).status);
        assertEquals(1,db.count("SELECT COUNT(*) FROM task_events WHERE task_id=?",tid));
        var a=client();String at=login(a,"admin");
        assertEquals(200,call(a,at,"PATCH","/api/tasks/"+tid,Map.of("status","approved","decision","reviewed")).status);
    }

}
