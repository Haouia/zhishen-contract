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
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import static org.junit.jupiter.api.Assertions.*;

/** Destructive fixture reset is guarded to the explicitly selected test schema only. */
@EnabledIfEnvironmentVariable(named="RUN_MYSQL_TESTS",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"review.async-enabled=false","review.worker-enabled=false","review.provider=mock","app.demo.enabled=true","app.demo.password=Demo2026!!"})
class MysqlWebsiteTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        String url=System.getenv("TEST_DB_URL");
        TestInstanceGuard.assertSafeTestInstance();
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
    byte[] docx(String content)throws Exception {
        try(var doc=new XWPFDocument();var out=new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText(content);doc.write(out);return out.toByteArray();
        }
    }
    Result multipart(HttpClient client,String token,String path,byte[] file,String filename,String mime,Map<String,String> fields)throws Exception {
        String boundary="----zhishen-docx-test";var out=new ByteArrayOutputStream();
        for(var field:fields.entrySet()) {
            out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+field.getKey()+"\"\r\n\r\n"+field.getValue()+"\r\n").getBytes(StandardCharsets.UTF_8));
        }
        out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\""+filename+"\"\r\nContent-Type: "+mime+"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(file);out.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20))
                .header("Content-Type","multipart/form-data; boundary="+boundary);
        if(token!=null)request.header("X-CSRF-Token",token);
        var response=client.send(request.POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build(),HttpResponse.BodyHandlers.ofString());
        JsonNode node;try{node=mapper.readTree(response.body());}catch(Exception e){node=mapper.createObjectNode();}
        return new Result(response.statusCode(),node,response.body(),response.headers());
    }
    Result multipart(String path,byte[] file,Map<String,String> fields)throws Exception {
        return multipart(owner,csrf,path,file,"虚构合同.docx","application/vnd.openxmlformats-officedocument.wordprocessingml.document",fields);
    }
    HttpResponse<byte[]> source(HttpClient client,String path)throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
    }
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
    @Test void draftPreviewRequiresPermissionAndSavedVersionKeepsMarker()throws Exception {
        long before=db.count("SELECT COUNT(*) FROM contracts");
        var fields=Map.of("category","技术服务","party_a","虚构甲方","scope","虚构系统维护");
        assertEquals(401,call(client(),null,"POST","/api/drafts/preview",fields).status);
        assertEquals(403,call(owner,null,"POST","/api/drafts/preview",fields).status);
        var reviewer=client();String reviewerCsrf=login(reviewer,"reviewer");
        assertEquals(403,call(reviewer,reviewerCsrf,"POST","/api/drafts/preview",fields).status);
        var preview=call("POST","/api/drafts/preview",fields);assertEquals(200,preview.status,preview.raw);
        assertEquals(before,db.count("SELECT COUNT(*) FROM contracts"));
        assertTrue(preview.json.path("content").asText().contains("【待填写：付款安排】"));
        String edited=preview.json.path("content").asText().replace("【待填写：付款安排】","虚构付款安排");
        var saved=call("POST","/api/contracts",Map.of("title","虚构服务合同","category","技术服务","content",edited,"draft_template",DraftService.TEMPLATE));
        assertEquals(200,saved.status,saved.raw);
        var detail=detail(saved.json.path("id").asLong());
        assertEquals("演示草稿 · "+DraftService.TEMPLATE,detail.path("versions").get(0).path("note").asText());
        assertEquals(edited,detail.path("versions").get(0).path("content").asText());
        assertEquals(1,db.count("SELECT COUNT(*) FROM contracts WHERE id=?",saved.json.path("id").asLong()));
    }
    @Test void docxPreviewCommitVersionAndSourceAreBoundTogether()throws Exception {
        byte[] first=docx("虚构合同第一版：付款时间为验收后十日");
        var preview=multipart("/api/docx/preview",first,Map.of());assertEquals(200,preview.status,preview.raw);
        assertEquals("虚构合同第一版：付款时间为验收后十日",preview.json.path("content").asText());
        long before=db.count("SELECT COUNT(*) FROM contracts");
        var mismatch=multipart("/api/docx/contracts",first,Map.of("sha256","0".repeat(64),"title","虚构 DOCX 合同","category","技术服务"));
        assertEquals(409,mismatch.status,mismatch.raw);assertEquals(before,db.count("SELECT COUNT(*) FROM contracts"));
        var created=multipart("/api/docx/contracts",first,Map.of("sha256",preview.json.path("sha256").asText(),"title","虚构 DOCX 合同","category","技术服务"));
        assertEquals(200,created.status,created.raw);long cid=created.json.path("id").asLong();
        var detail=detail(cid);long firstId=detail.path("versions").get(0).path("id").asLong();
        assertEquals(1,detail.path("source_files").size());assertEquals(firstId,detail.path("source_files").get(0).path("version_id").asLong());
        assertEquals(detail.path("versions").get(0).path("content").asText(),preview.json.path("content").asText());
        String firstPath="/api/docx/contracts/"+cid+"/versions/"+firstId+"/source";
        var firstDownload=source(owner,firstPath);assertEquals(200,firstDownload.statusCode());assertArrayEquals(first,firstDownload.body());
        assertTrue(firstDownload.headers().firstValue("content-disposition").orElse("").startsWith("attachment;"));
        byte[] second=docx("虚构合同第二版：付款时间为验收后二十日");
        var next=multipart("/api/docx/preview",second,Map.of("contract_id",String.valueOf(cid)));
        assertEquals(200,next.status,next.raw);assertEquals(firstId,next.json.path("base_version_id").asLong());
        String path="/api/docx/contracts/"+cid+"/versions";
        var stale=multipart(path,second,Map.of("sha256",next.json.path("sha256").asText(),"base_version_id","999999","note","过期预览"));
        assertEquals(409,stale.status,stale.raw);assertEquals(1,db.count("SELECT COUNT(*) FROM versions WHERE contract_id=?",cid));
        var saved=multipart(path,second,Map.of("sha256",next.json.path("sha256").asText(),"base_version_id",String.valueOf(firstId),"note","DOCX 更新"));
        assertEquals(200,saved.status,saved.raw);detail=detail(cid);long secondId=detail.path("versions").get(0).path("id").asLong();
        assertEquals(2,detail.path("source_files").size());assertArrayEquals(first,source(owner,firstPath).body());
        assertArrayEquals(second,source(owner,"/api/docx/contracts/"+cid+"/versions/"+secondId+"/source").body());
        assertEquals(409,multipart(path,second,Map.of("sha256",next.json.path("sha256").asText(),"base_version_id",String.valueOf(firstId),"note","重复" )).status);
        assertEquals(2,db.count("SELECT COUNT(*) FROM contract_files WHERE contract_id=?",cid));
        assertEquals(200,call("DELETE","/api/contracts/"+cid,Map.of()).status);
        assertEquals(0,db.count("SELECT COUNT(*) FROM contract_files WHERE contract_id=?",cid));
    }
    @Test void docxAuthRevocationAndInvalidFilesLeaveNoRows()throws Exception {
        byte[] file=docx("虚构文本");long before=db.count("SELECT COUNT(*) FROM contract_files");
        assertEquals(403,multipart(owner,null,"/api/docx/preview",file,"虚构合同.docx","application/vnd.openxmlformats-officedocument.wordprocessingml.document",Map.of()).status);
        assertEquals(400,raw(owner,"POST","/api/docx/preview","--missing--\r\n",Map.of("Content-Type","multipart/form-data; boundary=missing","X-CSRF-Token",csrf)).status);
        assertEquals(415,multipart(owner,csrf,"/api/docx/preview",file,"虚构合同.docx","text/plain",Map.of()).status);
        assertEquals(422,multipart("/api/docx/preview","not a zip".getBytes(StandardCharsets.UTF_8),Map.of()).status);
        assertEquals(413,multipart("/api/docx/preview",new byte[2097153],Map.of()).status);
        assertEquals(before,db.count("SELECT COUNT(*) FROM contract_files"));
        var preview=multipart("/api/docx/preview",file,Map.of());
        var reviewer=client();String reviewerCsrf=login(reviewer,"reviewer");
        assertEquals(403,multipart(reviewer,reviewerCsrf,"/api/docx/preview",file,"虚构合同.docx","application/vnd.openxmlformats-officedocument.wordprocessingml.document",Map.of()).status);
        var created=multipart("/api/docx/contracts",file,Map.of("sha256",preview.json.path("sha256").asText(),"title","撤权测试合同","category","其他"));
        assertEquals(200,created.status,created.raw);long cid=created.json.path("id").asLong();long vid=detail(cid).path("versions").get(0).path("id").asLong();
        String path="/api/docx/contracts/"+cid+"/versions/"+vid+"/source";
        assertEquals(404,source(reviewer,path).statusCode());
        assertEquals(200,call("POST","/api/contracts/"+cid+"/members",Map.of("username","reviewer")).status);
        assertArrayEquals(file,source(reviewer,path).body());
        long reviewerId=db.one("SELECT id FROM users WHERE username='reviewer'").get("id") instanceof Number n?n.longValue():0;
        assertEquals(200,call("DELETE","/api/contracts/"+cid+"/members/"+reviewerId,Map.of()).status);
        assertEquals(404,source(reviewer,path).statusCode());
        assertEquals(200,call("POST","/api/contracts/"+cid+"/members",Map.of("username","reviewer","expires_at",Instant.now().plusSeconds(3600).toString())).status);
        assertEquals(200,source(reviewer,path).statusCode());
        db.update("UPDATE contract_members SET expires_at=UTC_TIMESTAMP()-INTERVAL 1 SECOND WHERE contract_id=?",cid);
        assertEquals(404,source(reviewer,path).statusCode());
        var task=call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","DOCX 临时复核","assignee_id",reviewerId,"due_date",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()));
        assertEquals(200,task.status,task.raw);assertEquals(200,source(reviewer,path).statusCode());
        long taskId=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        assertEquals(200,call("POST","/api/tasks/"+taskId+"/cancel",Map.of("reason","DOCX 下载撤权验证")).status);
        assertEquals(404,source(reviewer,path).statusCode());
    }
    @Test void concurrentDocxVersionUploadsCommitOnlyOneSource()throws Exception {
        long cid=create("虚构初始正文");long base=detail(cid).path("versions").get(0).path("id").asLong();
        byte[] file=docx("虚构并发 DOCX 新正文");
        var preview=multipart("/api/docx/preview",file,Map.of("contract_id",String.valueOf(cid)));
        assertEquals(200,preview.status,preview.raw);
        String path="/api/docx/contracts/"+cid+"/versions";
        var fields=Map.of("sha256",preview.json.path("sha256").asText(),"base_version_id",String.valueOf(base),"note","并发导入");
        var results=race(()->multipart(path,file,fields),()->multipart(path,file,fields));
        assertEquals(1,results.stream().filter(r->r.status==200).count());
        assertEquals(1,results.stream().filter(r->r.status==409).count());
        assertEquals(2,db.count("SELECT COUNT(*) FROM versions WHERE contract_id=?",cid));
        assertEquals(1,db.count("SELECT COUNT(*) FROM contract_files WHERE contract_id=?",cid));
    }
    @Test void hostileOriginIsRejected()throws Exception {assertEquals(403,raw(owner,"GET","/api/bootstrap",null,Map.of("Origin","https://evil.example")).status);}
    @Test void staticHeadersAndPathWhitelist()throws Exception {var r=raw(client(),"GET","/",null,Map.of());assertEquals(200,r.status);assertTrue(r.headers.firstValue("content-security-policy").orElse("").contains("script-src 'self'"));assertEquals(404,raw(client(),"GET","/application.yml",null,Map.of()).status);}
    @Test void invalidJsonTypesDuplicatesAndSize()throws Exception {for(String body:List.of("[]","{broken","{\"a\":1,\"a\":2}","{} {}"))assertEquals(400,raw(client(),"POST","/api/login",body,Map.of("Content-Type","application/json")).status);assertEquals(415,raw(client(),"POST","/api/login","{}",Map.of("Content-Type","text/plain")).status);assertEquals(413,raw(client(),"POST","/api/login","x".repeat(65537),Map.of("Content-Type","application/json")).status);}
    @Test void membersCannotUseAdminRoutes()throws Exception {assertEquals(403,call("GET","/api/users",null).status);assertEquals(403,call("GET","/api/audit",null).status);}
    @Test void modelCostRoutesRequireAdminAndCsrf()throws Exception {
        costLedger(910001,"UNRESOLVED");
        assertEquals(403,call("GET","/api/admin/model-costs",null).status);
        assertEquals(403,call("POST","/api/admin/model-costs/910001/reconcile",Map.of("reference","INV-1","amount","1.00","reason","人工核对")).status);
        var admin=client();String token=login(admin,"admin");
        assertEquals(403,call(admin,null,"POST","/api/admin/model-costs/910001/reconcile",Map.of("reference","INV-1","amount","1.00","reason","人工核对")).status);
        var summary=call(admin,token,"GET","/api/admin/model-costs",null);
        assertEquals(200,summary.status,summary.raw);assertEquals(1,summary.json.path("ledger").size());assertEquals(1,summary.json.path("days").get(0).path("unresolved").asInt());
    }
    @Test void reconciliationValidatesDecimalAndReferenceBoundaries()throws Exception {
        costLedger(910002,"ESTIMATED");var admin=client();String token=login(admin,"admin");String path="/api/admin/model-costs/910002/reconcile";
        for(Object amount:List.of(-1,1,"-1","1e2",".1","1.","0.000000001","1000000.00000001","9999999"))
            assertEquals(400,call(admin,token,"POST",path,Map.of("reference","INV-BOUNDARY","amount",amount,"reason","边界核对")).status,String.valueOf(amount));
        assertEquals(400,call(admin,token,"POST",path,Map.of("reference","账单 1","amount","1.00","reason","边界核对")).status);
        assertEquals(0,db.count("SELECT COUNT(*) FROM model_bill_records"));assertEquals("ESTIMATED",db.one("SELECT status FROM model_cost_ledger WHERE attempt_id=910002").get("status"));
        assertEquals(200,call(admin,token,"POST",path,Map.of("reference","INV-BOUNDARY","amount","1000000.00000000","reason","边界核对")).status);
        assertEquals("1000000.00000000",db.one("SELECT actual_amount FROM model_cost_ledger WHERE attempt_id=910002").get("actual_amount").toString());
    }
    @Test void identicalReconciliationIsIdempotentAndDifferentContentCannotOverwrite()throws Exception {
        costLedger(910003,"ESTIMATED");var admin=client();String token=login(admin,"admin");String path="/api/admin/model-costs/910003/reconcile";
        var payload=Map.of("reference","INV-IDEMPOTENT","amount","12.34000000","reason","人工核对虚构账单");
        assertEquals(200,call(admin,token,"POST",path,payload).status);assertEquals(200,call(admin,token,"POST",path,payload).status);
        for(var changed:List.of(
            Map.of("reference","INV-CHANGED","amount","12.34000000","reason","人工核对虚构账单"),
            Map.of("reference","INV-IDEMPOTENT","amount","12.34000001","reason","人工核对虚构账单"),
            Map.of("reference","INV-IDEMPOTENT","amount","12.34000000","reason","不同说明")))
            assertEquals(409,call(admin,token,"POST",path,changed).status);
        assertEquals(1,db.count("SELECT COUNT(*) FROM model_bill_records WHERE attempt_id=910003"));assertEquals(1,db.count("SELECT COUNT(*) FROM audit WHERE action='核对模型账单' AND target='910003'"));
        var row=db.one("SELECT status,actual_amount FROM model_cost_ledger WHERE attempt_id=910003");assertEquals("RECONCILED",row.get("status"));assertEquals("12.34000000",row.get("actual_amount").toString());
    }
    @Test void reconciliationRejectsReservedMissingAndReusedReferences()throws Exception {
        costLedger(910004,"RESERVED");costLedger(910005,"ESTIMATED");costLedger(910006,"UNRESOLVED");var admin=client();String token=login(admin,"admin");
        var payload=Map.of("reference","INV-UNIQUE","amount","2.00","reason","人工核对");
        assertEquals(409,call(admin,token,"POST","/api/admin/model-costs/910004/reconcile",payload).status);
        assertEquals(404,call(admin,token,"POST","/api/admin/model-costs/999999/reconcile",payload).status);
        assertEquals(200,call(admin,token,"POST","/api/admin/model-costs/910005/reconcile",payload).status);
        assertEquals(409,call(admin,token,"POST","/api/admin/model-costs/910006/reconcile",payload).status);
        assertEquals("UNRESOLVED",db.one("SELECT status FROM model_cost_ledger WHERE attempt_id=910006").get("status"));
    }
    @Test void concurrentReconciliationPreservesUniqueReferenceAndIdempotency()throws Exception {
        for(long aid=910007;aid<=910009;aid++)costLedger(aid,"ESTIMATED");var admin=client();String token=login(admin,"admin");
        var shared=Map.of("reference","INV-RACE","amount","3.00","reason","并发账单号核对");
        var uniqueRace=race(()->call(admin,token,"POST","/api/admin/model-costs/910007/reconcile",shared),()->call(admin,token,"POST","/api/admin/model-costs/910008/reconcile",shared));
        assertEquals(1,uniqueRace.stream().filter(result->result.status==200).count());assertEquals(1,uniqueRace.stream().filter(result->result.status==409).count());
        assertTrue(uniqueRace.stream().filter(result->result.status==409).allMatch(result->!result.raw.toLowerCase(Locale.ROOT).contains("sql")),uniqueRace.toString());
        var identical=Map.of("reference","INV-SAME-REQUEST","amount","4.00","reason","相同请求核对");
        var sameRace=race(()->call(admin,token,"POST","/api/admin/model-costs/910009/reconcile",identical),()->call(admin,token,"POST","/api/admin/model-costs/910009/reconcile",identical));
        assertTrue(sameRace.stream().allMatch(result->result.status==200),sameRace.toString());assertEquals(2,db.count("SELECT COUNT(*) FROM model_bill_records"));
        assertEquals(1,db.count("SELECT COUNT(*) FROM model_bill_records WHERE attempt_id=910009"));assertEquals(1,db.count("SELECT COUNT(*) FROM audit WHERE action='核对模型账单' AND target='910009'"));
    }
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
    @Test void manualVersionExportWorksWithoutModelReportAndChecksCurrentPermission()throws Exception {
        long cid=create("虚构人工复核文本");long vid=detail(cid).path("versions").get(0).path("id").asLong();
        var reviewer=client();String reviewerCsrf=login(reviewer,"reviewer");
        assertEquals(404,call(reviewer,reviewerCsrf,"GET","/api/contracts/"+cid+"/versions/"+vid+"/export",null).status);
        assertEquals(200,call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","人工核对","assignee_id",3,"due_date","2099-01-01")).status);
        long taskId=detail(cid).path("tasks").get(0).path("id").asLong();
        assertEquals(200,call(reviewer,reviewerCsrf,"PATCH","/api/tasks/"+taskId,Map.of("status","approved","decision","已核对虚构事实")).status);
        var exported=call("GET","/api/contracts/"+cid+"/versions/"+vid+"/export",null);
        assertEquals(200,exported.status);assertEquals("虚构人工复核文本",exported.json.path("content").asText());
        assertEquals("已核对虚构事实",exported.json.path("human_reviews").get(0).path("decision").asText());
        assertEquals(0,detail(cid).path("reports").size());
        assertEquals(404,call(reviewer,reviewerCsrf,"GET","/api/contracts/"+cid+"/versions/"+vid+"/export",null).status);
    }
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
    long addUser(String username,String role){return db.insert("INSERT INTO users(username,name,password,role,created_at) VALUES(?,?,?,?,?)",username,username,Values.password("Demo2026!!"),role,Db.now());}
    void costLedger(long aid,String status){
        Object estimate=Set.of("ESTIMATED","RECONCILED").contains(status)?new java.math.BigDecimal("1.25000000"):null;
        Object actual="RECONCILED".equals(status)?new java.math.BigDecimal("1.50000000"):null;
        db.update("INSERT INTO model_cost_ledger(attempt_id,user_id,usage_date,input_price,output_price,reserved_amount,estimated_amount,actual_amount,status,created_at,updated_at) VALUES(?,2,UTC_DATE(),1,2,1.00000000,?,?,?,UTC_TIMESTAMP(),UTC_TIMESTAMP())",aid,estimate,actual,status);
    }
    List<Result> race(Callable<Result> first,Callable<Result> second)throws Exception {
        var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
        Callable<Result> a=()->{ready.countDown();assertTrue(start.await(10,TimeUnit.SECONDS));return first.call();};
        Callable<Result> b=()->{ready.countDown();assertTrue(start.await(10,TimeUnit.SECONDS));return second.call();};
        try(var executor=Executors.newFixedThreadPool(2)){
            var one=executor.submit(a);var two=executor.submit(b);assertTrue(ready.await(10,TimeUnit.SECONDS));start.countDown();
            return List.of(one.get(20,TimeUnit.SECONDS),two.get(20,TimeUnit.SECONDS));
        }
    }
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
    @Test void personalContractsRequireCurrentAccessAndCompletedOwnReview()throws Exception {
        long cid=create();
        assertTrue(hasId(call("GET","/api/lists/contracts?mine=owned",null).json.path("items"),"id",cid));
        assertEquals(400,call("GET","/api/lists/contracts?mine=all",null).status);
        var reviewer=client();String token=login(reviewer,"reviewer");
        assertFalse(hasId(call(reviewer,token,"GET","/api/lists/contracts?mine=reviewed",null).json.path("items"),"id",cid));
        assertEquals(200,call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","个人合同复核","assignee_id",3,"due_date","2099-01-01")).status);
        long taskId=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        assertEquals(200,call(reviewer,token,"PATCH","/api/tasks/"+taskId,Map.of("status","approved","decision","已核对虚构合同")).status);
        assertFalse(hasId(call(reviewer,token,"GET","/api/lists/contracts?mine=reviewed",null).json.path("items"),"id",cid));
        assertEquals(404,call(reviewer,token,"GET","/api/contracts/"+cid,null).status);
        grant(cid,"reviewer");
        assertTrue(hasId(call(reviewer,token,"GET","/api/lists/contracts?mine=reviewed",null).json.path("items"),"id",cid));
        assertEquals(200,call(reviewer,token,"GET","/api/contracts/"+cid,null).status);
        assertEquals(200,call("DELETE","/api/contracts/"+cid+"/members/3",null).status);
        assertFalse(hasId(call(reviewer,token,"GET","/api/lists/contracts?mine=reviewed",null).json.path("items"),"id",cid));
    }
    // Direct fixtures exercise existing/shared datasets beyond the per-owner creation quota.
    long catalogFixture(String title,long ownerId,Long projectId) {
        long cid=db.insert("INSERT INTO contracts(owner_id,project_id,title,category,status,created_at,updated_at) VALUES(?,?,?,'其他','reviewed','2026-01-01','2026-01-01')",ownerId,projectId,title);
        long vid=db.insert("INSERT INTO versions(contract_id,number,content,created_at) VALUES(?,1,?,'2026-01-01')",cid,review.sampleContent("A"));
        db.update("INSERT INTO reports(contract_id,version_id,output,sample_id,mode,created_at) SELECT ?,?,output,'A','mock','2026-01-01' FROM reports WHERE id=1",cid,vid);
        db.update("INSERT INTO tasks(contract_id,version_id,assignee_id,creator_id,title,due_date,status,created_at) VALUES(?,?,1,?,?,'2026-12-01','cancelled','2026-01-01')",cid,vid,ownerId,"Task "+title);
        return cid;
    }
    String query(String value){return URLEncoder.encode(value,java.nio.charset.StandardCharsets.UTF_8);}
    List<Long> ids(JsonNode rows){var ids=new ArrayList<Long>();rows.forEach(row->ids.add(row.path("id").asLong()));return ids;}
    @Test void allCatalogsPageBeyondBootstrapAndRetreatAfterLastDeletion()throws Exception {
        long pid=call("POST","/api/projects",Map.of("name","CatalogA1")).json.path("id").asLong(),last=0;
        for(int i=0;i<101;i++)last=catalogFixture("CatalogA1 "+i,2,pid);
        var bootstrap=call("GET","/api/bootstrap",null).json;
        assertEquals(105,bootstrap.path("totals").path("contracts").asInt());
        for(String type:List.of("contracts","tasks","reports")){
            assertEquals(100,bootstrap.path(type).size(),type);
            var actual=new ArrayList<Long>();
            for(int page=1;page<=3;page++){
                var r=call("GET","/api/lists/"+type+"?project_id="+pid+"&size=50&page="+page+"&sort=created&direction=asc",null);
                assertEquals(200,r.status,r.raw);assertEquals(101,r.json.path("total").asInt());assertEquals(3,r.json.path("pages").asInt());
                assertEquals(page==3?1:50,r.json.path("items").size());actual.addAll(ids(r.json.path("items")));
            }
            String sql=type.equals("contracts")?"SELECT id FROM contracts WHERE project_id=? ORDER BY id":"SELECT x.id FROM "+type+" x JOIN contracts c ON c.id=x.contract_id WHERE c.project_id=? ORDER BY x.id";
            assertEquals(db.all(sql,pid).stream().map(row->((Number)row.get("id")).longValue()).toList(),actual,type);
            var lastPage=call("GET","/api/lists/"+type+"?project_id="+pid+"&size=50&page=10000",null).json;
            assertEquals(3,lastPage.path("page").asInt());
            var empty=call("GET","/api/lists/"+type+"?q=nonexistent&page=10000",null).json;
            assertEquals(0,empty.path("total").asInt());assertEquals(0,empty.path("items").size());assertEquals(1,empty.path("page").asInt());assertEquals(1,empty.path("pages").asInt());
        }
        assertEquals(200,call("DELETE","/api/contracts/"+last,null).status);
        for(String type:List.of("contracts","tasks","reports")){
            var r=call("GET","/api/lists/"+type+"?project_id="+pid+"&size=50&page=3",null).json;
            assertEquals(100,r.path("total").asInt());assertEquals(2,r.path("page").asInt());assertEquals(50,r.path("items").size());
        }
    }
    @Test void catalogCreationSortIsDistinctFromUpdateAndTiesUseId()throws Exception {
        long a=catalogFixture("SortA1",2,null),b=catalogFixture("SortA1",2,null),c=catalogFixture("SortA1",2,null);
        db.update("UPDATE contracts SET updated_at='2026-02-01' WHERE id=?",a);
        db.update("UPDATE contracts SET created_at='2026-01-02' WHERE id IN (?,?)",b,c);
        assertEquals(List.of(a,b,c),ids(call("GET","/api/lists/contracts?q=SortA1&sort=created&direction=asc",null).json.path("items")));
        assertEquals(List.of(c,b,a),ids(call("GET","/api/lists/contracts?q=SortA1&sort=created&direction=desc",null).json.path("items")));
        assertEquals(List.of(a,c,b),ids(call("GET","/api/lists/contracts?q=SortA1&sort=updated",null).json.path("items")));
        for(String type:List.of("contracts","tasks","reports")){
            var asc=ids(call("GET","/api/lists/"+type+"?q=SortA1&sort=title&direction=asc",null).json.path("items"));
            var desc=ids(call("GET","/api/lists/"+type+"?q=SortA1&sort=title&direction=desc",null).json.path("items"));
            assertEquals(3,asc.size());assertEquals(asc.reversed(),desc);
        }
    }
    @Test void catalogSearchEscapesWildcardsAndTreatsSqlAsText()throws Exception {
        for(String text:List.of("Literal%percent","Literal_under","Literal!bang","Literal' OR 1=1 --"))catalogFixture(text,2,null);
        for(String type:List.of("contracts","tasks","reports")){
            for(String text:List.of("%","_","!","' OR 1=1 --")){
                var r=call("GET","/api/lists/"+type+"?q="+query(text),null);
                assertEquals(200,r.status,r.raw);assertEquals(1,r.json.path("total").asInt(),type+text);
                assertEquals(1,r.json.path("items").size());
            }
        }
        long cid=catalogFixture("ContractOnlyQuery",2,null);
        db.update("UPDATE tasks SET title='Unrelated task name' WHERE contract_id=?",cid);
        assertEquals(1,call("GET","/api/lists/tasks?q=ContractOnlyQuery",null).json.path("total").asInt());
        db.update("UPDATE contracts SET counterparty='CounterpartyOnly' WHERE id=?",cid);
        for(String type:List.of("contracts","tasks","reports"))assertEquals(1,call("GET","/api/lists/"+type+"?q=CounterpartyOnly",null).json.path("total").asInt());
    }
    @Test void catalogCountsAndProjectFiltersNeverRevealUnreadableContracts()throws Exception {
        long pid=db.insert("INSERT INTO projects(owner_id,name,created_at) VALUES(1,'PrivateA1',?)",Db.now());
        long hidden=catalogFixture("PrivateA1",1,pid),shared=catalogFixture("SharedA1",2,null);
        grant(shared,"reviewer");
        var reviewer=client();String rs=login(reviewer,"reviewer");var admin=client();String as=login(admin,"admin");
        for(String type:List.of("contracts","tasks","reports")){
            for(String filter:List.of("q=PrivateA1","project_id="+pid)){
                for(var r:List.of(call("GET","/api/lists/"+type+"?"+filter,null),call(reviewer,rs,"GET","/api/lists/"+type+"?"+filter,null))){
                    assertEquals(200,r.status,r.raw);assertEquals(0,r.json.path("total").asInt());assertEquals(0,r.json.path("items").size());
                }
                assertEquals(1,call(admin,as,"GET","/api/lists/"+type+"?"+filter,null).json.path("total").asInt());
            }
            var r=call(reviewer,rs,"GET","/api/lists/"+type+"?q=SharedA1",null).json;
            // An explicit viewer reads reports, but not tasks assigned to/created by somebody else.
            assertEquals(type.equals("tasks")?0:1,r.path("total").asInt(),type);
            assertEquals(1,call("GET","/api/lists/"+type+"?q=SharedA1",null).json.path("total").asInt());
            assertFalse(hasId(call("GET","/api/lists/"+type,null).json.path("items"),type.equals("contracts")?"id":"contract_id",hidden));
        }
        assertEquals(1,call(reviewer,rs,"GET","/api/lists/tasks?status=pending",null).json.path("total").asInt());
        db.update("UPDATE tasks SET assignee_id=3 WHERE contract_id=?",shared);
        assertEquals(1,call(reviewer,rs,"GET","/api/lists/tasks?q=SharedA1",null).json.path("total").asInt());
        assertEquals(200,call("DELETE","/api/contracts/"+shared+"/members/3",null).status);
        for(String type:List.of("contracts","tasks","reports"))assertEquals(0,call(reviewer,rs,"GET","/api/lists/"+type+"?q=SharedA1",null).json.path("total").asInt());
    }
    @Test void catalogStatusProjectAndDueFiltersCompose()throws Exception {
        long pid=call("POST","/api/projects",Map.of("name","FilterA1Project")).json.path("id").asLong();
        long a=catalogFixture("FilterA1 Alpha",2,pid),b=catalogFixture("FilterA1 Beta",2,pid);
        db.update("UPDATE tasks SET due_date='2026-11-01' WHERE contract_id=?",b);
        var tasks=call("GET","/api/lists/tasks?q=FilterA1Project&project_id="+pid+"&status=cancelled&sort=due&direction=asc",null).json.path("items");
        assertEquals(2,tasks.size());assertEquals(b,tasks.get(0).path("contract_id").asLong());assertEquals(a,tasks.get(1).path("contract_id").asLong());
        assertEquals(0,call("GET","/api/lists/tasks?project_id="+pid+"&status=pending",null).json.path("total").asInt());
        assertEquals(2,call("GET","/api/lists/contracts?project_id="+pid+"&status=reviewed",null).json.path("total").asInt());
        assertEquals(0,call("GET","/api/lists/contracts?project_id="+pid+"&status=draft",null).json.path("total").asInt());
        assertEquals(2,call("GET","/api/lists/reports?project_id="+pid+"&status=mock",null).json.path("total").asInt());
        assertEquals(0,call("GET","/api/lists/reports?project_id="+pid+"&status=http",null).json.path("total").asInt());
    }
    @Test void allCatalogsRejectInvalidPaginationFiltersAndUnauthenticatedAccess()throws Exception {
        for(String type:List.of("contracts","tasks","reports")){
            assertEquals(401,call(client(),null,"GET","/api/lists/"+type,null).status);
            for(String params:List.of("page=0","page=-1","page=10001","page=1.5","size=0","size=51","page=1&page=2","sort=id","sort=title%3BDROP","direction=down","status=unknown","project_id=-1","project_id=abc","q="+query("x".repeat(81)))){
                assertEquals(400,call("GET","/api/lists/"+type+"?"+params,null).status,type+params);
            }
        }
        for(String type:List.of("contracts","reports"))assertEquals(400,call("GET","/api/lists/"+type+"?sort=due",null).status);
    }
    @Test void expirationIsEnforcedAcrossEveryReadEntry()throws Exception {
        long cid=create();call("POST","/api/contracts/"+cid+"/review",Map.of());
        var detail=detail(cid);long rid=detail.path("reports").get(0).path("id").asLong(),qid=detail.path("review_requests").get(0).path("id").asLong();
        assertEquals(200,call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","权限入口核对","assignee_id",1,"due_date","2099-01-01")).status);
        long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);var r=client();String token=login(r,"reviewer");
        assertEquals(200,call("POST","/api/contracts/"+cid+"/members",Map.of("username","reviewer","expires_at",Instant.now().plusSeconds(3600).toString())).status);
        assertEquals(200,call(r,token,"GET","/api/contracts/"+cid,null).status);
        assertEquals(200,call(r,token,"GET","/api/reports/"+rid+"/export",null).status);
        assertEquals(200,call(r,token,"GET","/api/review-requests/"+qid,null).status);
        for(String type:List.of("contracts","reports"))assertTrue(hasId(call(r,token,"GET","/api/lists/"+type,null).json.path("items"),type.equals("reports")?"contract_id":"id",cid),type);
        assertFalse(hasId(call(r,token,"GET","/api/lists/tasks",null).json.path("items"),"id",tid));
        var before=call(r,token,"GET","/api/bootstrap",null).json;
        assertTrue(hasId(before.path("contracts"),"id",cid));assertFalse(hasId(before.path("tasks"),"id",tid));assertTrue(hasId(before.path("reports"),"id",rid));assertTrue(hasId(before.path("notifications"),"contract_id",cid));
        db.update("UPDATE contract_members SET expires_at=UTC_TIMESTAMP()-INTERVAL 1 SECOND WHERE contract_id=?",cid);
        for(String url:List.of("/api/contracts/"+cid,"/api/reports/"+rid+"/export","/api/review-requests/"+qid))assertEquals(404,call(r,token,"GET",url,null).status,url);
        assertEquals(404,call(r,token,"POST","/api/contracts/"+cid+"/comments",Map.of("content","no access")).status);
        for(String type:List.of("contracts","tasks","reports"))assertFalse(hasId(call(r,token,"GET","/api/lists/"+type,null).json.path("items"),type.equals("reports")?"contract_id":"id",type.equals("tasks")?tid:cid),type);
        var after=call(r,token,"GET","/api/bootstrap",null).json;
        assertFalse(hasId(after.path("contracts"),"id",cid));assertFalse(hasId(after.path("tasks"),"id",tid));assertFalse(hasId(after.path("reports"),"id",rid));assertFalse(hasId(after.path("notifications"),"contract_id",cid));
        assertEquals(400,call("POST","/api/contracts/"+cid+"/members",Map.of("username","reviewer","expires_at","2000-01-01T00:00:00Z")).status);
    }
    @Test void bulkGrantsAreAtomicAndCanExtendExpiry()throws Exception {
        long cid=create(),valid=addUser("aaa_valid","member"),disabled=addUser("zzz_disabled","member");db.update("UPDATE users SET active=0 WHERE id=?",disabled);
        long auditBefore=db.count("SELECT COUNT(*) FROM audit"),noticeBefore=db.count("SELECT COUNT(*) FROM notifications");
        assertEquals(400,call("POST","/api/contracts/"+cid+"/members/batch",Map.of("usernames",List.of("aaa_valid","zzz_disabled"))).status);
        assertEquals(0,db.count("SELECT COUNT(*) FROM contract_members WHERE contract_id=?",cid));
        assertEquals(auditBefore,db.count("SELECT COUNT(*) FROM audit"));assertEquals(noticeBefore,db.count("SELECT COUNT(*) FROM notifications"));
        assertEquals(400,call("POST","/api/contracts/"+cid+"/members/batch",Map.of("usernames",List.of("reviewer","reviewer"))).status);
        String oldExpiry=Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        assertEquals(200,call("POST","/api/contracts/"+cid+"/members/batch",Map.of("usernames",List.of("reviewer"),"expires_at",oldExpiry)).status);
        long grantAudits=db.count("SELECT COUNT(*) FROM audit WHERE action='授权合同成员' AND target=?",cid+":3"),grantNotices=db.count("SELECT COUNT(*) FROM notifications WHERE user_id=3 AND contract_id=?",cid);
        assertEquals(200,call("POST","/api/contracts/"+cid+"/members/batch",Map.of("usernames",List.of("reviewer"),"expires_at",oldExpiry)).status);
        assertEquals(grantAudits,db.count("SELECT COUNT(*) FROM audit WHERE action='授权合同成员' AND target=?",cid+":3"));assertEquals(grantNotices,db.count("SELECT COUNT(*) FROM notifications WHERE user_id=3 AND contract_id=?",cid));
        String extended=Instant.now().plusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        assertEquals(400,call("POST","/api/contracts/"+cid+"/members/batch",Map.of("usernames",List.of("reviewer","zzzz_missing"),"expires_at",extended)).status);
        assertEquals(oldExpiry,db.one("SELECT expires_at FROM contract_members WHERE contract_id=? AND user_id=3",cid).get("expires_at"));
        assertEquals(grantAudits,db.count("SELECT COUNT(*) FROM audit WHERE action='授权合同成员' AND target=?",cid+":3"));assertEquals(grantNotices,db.count("SELECT COUNT(*) FROM notifications WHERE user_id=3 AND contract_id=?",cid));
        assertEquals(200,call("POST","/api/contracts/"+cid+"/members",Map.of("username","reviewer")).status);
        assertNull(db.one("SELECT expires_at FROM contract_members WHERE contract_id=?",cid).get("expires_at"));
    }
    @Test void bulkGrantRejectsInvalidSizesTypesAndCaseAliases()throws Exception {
        long cid=create();addUser("CaseUser","member");addUser("caseuser","member");String path="/api/contracts/"+cid+"/members/batch";
        assertEquals(400,call("POST",path,Map.of("usernames",List.of())).status);
        assertEquals(400,call("POST",path,Map.of("usernames",java.util.stream.IntStream.range(0,21).mapToObj(i->"user"+i).toList())).status);
        assertEquals(400,call("POST",path,Map.of("usernames",List.of("CaseUser",3))).status);
        assertEquals(400,call("POST",path,Map.of("usernames",List.of("  "))).status);
        assertEquals(400,call("POST",path,Map.of("usernames",List.of("CaseUser","caseuser"))).status);
        assertEquals(0,db.count("SELECT COUNT(*) FROM contract_members WHERE contract_id=?",cid));
        long fullCid=create();var twenty=new ArrayList<String>();for(int i=0;i<20;i++){String username="bulk_user_"+i;addUser(username,"member");twenty.add(username);}
        var full=call("POST","/api/contracts/"+fullCid+"/members/batch",Map.of("usernames",twenty));assertEquals(200,full.status,full.raw);assertEquals(20,full.json.path("granted").asInt());assertEquals(20,db.count("SELECT COUNT(*) FROM contract_members WHERE contract_id=? AND active=1",fullCid));
    }
    @Test void memberExpiryUsesStoredSecondPrecisionAndExplicit366DayLimit()throws Exception {
        long cid=create();String path="/api/contracts/"+cid+"/members";Instant now=Instant.now();
        assertEquals(400,call("POST",path,Map.of("username","reviewer","expires_at",now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString())).status);
        assertEquals(400,call("POST",path,Map.of("username","reviewer","expires_at",now.plus(367,java.time.temporal.ChronoUnit.DAYS).toString())).status);
        assertEquals(400,call("POST",path,Map.of("username","reviewer","expires_at","2099-01-01T00:00:00")).status);
        String valid=now.plus(365,java.time.temporal.ChronoUnit.DAYS).plusNanos(987654321).toString();
        assertEquals(200,call("POST",path,Map.of("username","reviewer","expires_at",valid)).status);
        assertEquals(Instant.parse(valid).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString(),db.one("SELECT expires_at FROM contract_members WHERE contract_id=?",cid).get("expires_at"));
        String offset=java.time.OffsetDateTime.now(java.time.ZoneOffset.ofHours(8)).plusDays(30).withNano(0).toString();
        assertEquals(200,call("POST",path,Map.of("username","reviewer","expires_at",offset)).status);
        assertEquals(java.time.OffsetDateTime.parse(offset).toInstant().toString(),db.one("SELECT expires_at FROM contract_members WHERE contract_id=?",cid).get("expires_at"));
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
    @Test void taskHistoryReturnsAuthorizedCancelAndReassignEvents()throws Exception {
        long cid=create(),rid=db.count("SELECT id FROM users WHERE username='reviewer'"),aid=db.count("SELECT id FROM users WHERE username='admin'");
        assertEquals(200,call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","可追溯复核","assignee_id",rid,"due_date","2099-01-01")).status);
        long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        assertEquals(200,call("POST","/api/tasks/"+tid+"/reassign",Map.of("assignee_id",aid,"reason","交接 <script>仅作为文本</script>")).status);
        assertEquals(200,call("POST","/api/tasks/"+tid+"/cancel",Map.of("reason","范围发生变化")).status);
        var events=detail(cid).path("task_events");
        assertEquals(2,events.size());
        assertEquals("cancel",events.get(0).path("action").asText());
        assertEquals("范围发生变化",events.get(0).path("reason").asText());
        assertEquals("reassign",events.get(1).path("action").asText());
        assertEquals("交接 <script>仅作为文本</script>",events.get(1).path("reason").asText());
        assertEquals("可追溯复核",events.get(1).path("task_title").asText());
        var outsider=client();String token=login(outsider,"reviewer");
        assertEquals(404,call(outsider,token,"GET","/api/contracts/"+cid,null).status);
    }
    @Test void explicitViewerKeepsReadAccessButNotTaskAuthorityAfterReassign()throws Exception {
        long cid=create(),rid=db.count("SELECT id FROM users WHERE username='reviewer'"),aid=db.count("SELECT id FROM users WHERE username='admin'");
        grant(cid,"reviewer");
        call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","授权组合","assignee_id",rid,"due_date","2099-01-01"));
        long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);var reviewer=client();String token=login(reviewer,"reviewer");
        assertEquals(200,call("POST","/api/tasks/"+tid+"/reassign",Map.of("assignee_id",aid,"reason","更换负责人")).status);
        assertEquals(200,call(reviewer,token,"GET","/api/contracts/"+cid,null).status);
        assertEquals(404,call(reviewer,token,"PATCH","/api/tasks/"+tid,Map.of("status","approved","decision","越权处理")).status);
    }
    @Test void cancellationRestoresEverySupportedPriorStateAndRejectsUnknownHistory()throws Exception {
        long rid=db.count("SELECT id FROM users WHERE username='reviewer'");
        for(String prior:List.of("draft","reviewed","changes_requested")){
            long cid=create();db.update("UPDATE contracts SET status=? WHERE id=?",prior,cid);
            call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","状态恢复 "+prior,"assignee_id",rid,"due_date","2099-01-01"));
            long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
            assertEquals(200,call("POST","/api/tasks/"+tid+"/cancel",Map.of("reason","验证恢复")).status,prior);
            assertEquals(prior,detail(cid).path("contract").path("status").asText(),prior);
        }
        long cid=create();call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","旧任务","assignee_id",rid,"due_date","2099-01-01"));
        long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        db.update("UPDATE tasks SET prior_status='legacy_unknown' WHERE id=?",tid);
        var rejected=call("POST","/api/tasks/"+tid+"/cancel",Map.of("reason","不能猜测"));
        assertEquals(409,rejected.status);assertTrue(rejected.raw.contains("缺少可信"));
        assertEquals("pending",db.one("SELECT status FROM tasks WHERE id=?",tid).get("status"));
        assertEquals("in_review",db.one("SELECT status FROM contracts WHERE id=?",cid).get("status"));
        assertEquals(0,db.count("SELECT COUNT(*) FROM task_events WHERE task_id=?",tid));
    }
    @Test void cancellationAndCompletionRaceHasOneAtomicWinner()throws Exception {
        long cid=create(),rid=db.count("SELECT id FROM users WHERE username='reviewer'");
        call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","并发竞争","assignee_id",rid,"due_date","2099-01-01"));
        long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);var reviewer=client();String token=login(reviewer,"reviewer");
        List<Result> results;
        try(var executor=Executors.newFixedThreadPool(2)){
            var jobs=List.<Callable<Result>>of(
                ()->call("POST","/api/tasks/"+tid+"/cancel",Map.of("reason","并发取消")),
                ()->call(reviewer,token,"PATCH","/api/tasks/"+tid,Map.of("status","approved","decision","并发处理"))
            );
            var futures=executor.invokeAll(jobs);results=List.of(futures.get(0).get(),futures.get(1).get());
        }
        assertEquals(1,results.stream().filter(result->result.status==200).count());
        assertTrue(results.stream().filter(result->result.status!=200).allMatch(result->Set.of(404,409).contains(result.status)));
        var task=db.one("SELECT status FROM tasks WHERE id=?",tid);var contract=db.one("SELECT status FROM contracts WHERE id=?",cid);
        assertTrue(Set.of("cancelled","approved").contains(task.get("status")));
        assertEquals("cancelled".equals(task.get("status"))?"draft":"approved",contract.get("status"));
        assertEquals("cancelled".equals(task.get("status"))?1:0,db.count("SELECT COUNT(*) FROM task_events WHERE task_id=?",tid));
    }
    @Test void doubleCancelHasOneWinnerAndOneHistoryEvent()throws Exception {
        long cid=create(),rid=db.count("SELECT id FROM users WHERE username='reviewer'");
        call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","双取消","assignee_id",rid,"due_date","2099-01-01"));long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        var results=race(()->call("POST","/api/tasks/"+tid+"/cancel",Map.of("reason","取消一")),()->call("POST","/api/tasks/"+tid+"/cancel",Map.of("reason","取消二")));
        assertEquals(1,results.stream().filter(result->result.status==200).count());assertEquals(1,results.stream().filter(result->result.status==409).count());
        assertEquals("cancelled",db.one("SELECT status FROM tasks WHERE id=?",tid).get("status"));assertEquals(1,db.count("SELECT COUNT(*) FROM task_events WHERE task_id=? AND action='cancel'",tid));
    }
    @Test void doubleReassignSerializesBothValidHandoffs()throws Exception {
        long cid=create(),rid=db.count("SELECT id FROM users WHERE username='reviewer'"),next=addUser("reviewer_two","reviewer");
        call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","双转派","assignee_id",rid,"due_date","2099-01-01"));long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        var results=race(()->call("POST","/api/tasks/"+tid+"/reassign",Map.of("assignee_id",1,"reason","转派管理员")),()->call("POST","/api/tasks/"+tid+"/reassign",Map.of("assignee_id",next,"reason","转派复核员二")));
        assertTrue(results.stream().allMatch(result->result.status==200),results.toString());
        assertTrue(Set.of(1L,next).contains(((Number)db.one("SELECT assignee_id FROM tasks WHERE id=?",tid).get("assignee_id")).longValue()));
        assertEquals(2,db.count("SELECT COUNT(*) FROM task_events WHERE task_id=? AND action='reassign'",tid));assertEquals(2,db.count("SELECT COUNT(*) FROM audit WHERE action='转派复核任务' AND target LIKE ?",tid+":%"));
    }
    @Test void completionAndReassignRaceLeavesOneConsistentWinner()throws Exception {
        long cid=create(),rid=db.count("SELECT id FROM users WHERE username='reviewer'");
        call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","处理转派竞争","assignee_id",rid,"due_date","2099-01-01"));long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        var reviewer=client();String token=login(reviewer,"reviewer");
        var results=race(()->call(reviewer,token,"PATCH","/api/tasks/"+tid,Map.of("status","approved","decision","并发完成")),()->call("POST","/api/tasks/"+tid+"/reassign",Map.of("assignee_id",1,"reason","并发转派")));
        assertEquals(1,results.stream().filter(result->result.status==200).count());assertTrue(results.stream().filter(result->result.status!=200).allMatch(result->Set.of(404,409).contains(result.status)));
        var task=db.one("SELECT status,assignee_id FROM tasks WHERE id=?",tid);var contract=db.one("SELECT status FROM contracts WHERE id=?",cid);
        if("approved".equals(task.get("status"))){assertEquals("approved",contract.get("status"));assertEquals(rid,((Number)task.get("assignee_id")).longValue());assertEquals(0,db.count("SELECT COUNT(*) FROM task_events WHERE task_id=?",tid));}
        else {assertEquals("pending",task.get("status"));assertEquals("in_review",contract.get("status"));assertEquals(1L,((Number)task.get("assignee_id")).longValue());assertEquals(1,db.count("SELECT COUNT(*) FROM task_events WHERE task_id=? AND action='reassign'",tid));}
    }
    @Test void taskManagementRejectsInvalidInactiveOrIncompleteAssigneesWithoutWrites()throws Exception {
        long cid=create(),rid=db.count("SELECT id FROM users WHERE username='reviewer'"),inactive=addUser("inactive_reviewer","reviewer");db.update("UPDATE users SET active=0 WHERE id=?",inactive);
        call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","非法负责人","assignee_id",rid,"due_date","2099-01-01"));long tid=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        String path="/api/tasks/"+tid+"/reassign";long audits=db.count("SELECT COUNT(*) FROM audit"),notices=db.count("SELECT COUNT(*) FROM notifications");
        assertEquals(400,call("POST",path,Map.of("assignee_id",1)).status);
        assertEquals(409,call("POST",path,Map.of("assignee_id",rid,"reason","相同负责人")).status);
        assertEquals(400,call("POST",path,Map.of("assignee_id",2,"reason","普通成员")).status);
        assertEquals(400,call("POST",path,Map.of("assignee_id",inactive,"reason","停用复核员")).status);
        assertEquals(400,call("POST",path,Map.of("assignee_id",999999,"reason","不存在")).status);
        assertEquals(rid,((Number)db.one("SELECT assignee_id FROM tasks WHERE id=?",tid).get("assignee_id")).longValue());assertEquals(0,db.count("SELECT COUNT(*) FROM task_events WHERE task_id=?",tid));
        assertEquals(audits,db.count("SELECT COUNT(*) FROM audit"));assertEquals(notices,db.count("SELECT COUNT(*) FROM notifications"));
    }
    @Test void adminAndOwnerTaskPermissionsStayDistinct()throws Exception {
        long cid=create(),rid=db.count("SELECT id FROM users WHERE username='reviewer'"),outsiderId=addUser("other_owner","member");
        var outsider=client();String outsiderToken=login(outsider,"other_owner");var admin=client();String adminToken=login(admin,"admin");
        call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","权限差异一","assignee_id",rid,"due_date","2099-01-01"));long first=db.count("SELECT id FROM tasks WHERE contract_id=?",cid);
        assertEquals(404,call(outsider,outsiderToken,"POST","/api/tasks/"+first+"/cancel",Map.of("reason","无关 owner")).status);
        assertEquals(404,call("PATCH","/api/tasks/"+first,Map.of("status","approved","decision","owner 不可处理")).status);
        assertEquals(200,call(admin,adminToken,"POST","/api/tasks/"+first+"/cancel",Map.of("reason","管理员取消")).status);
        call("POST","/api/contracts/"+cid+"/tasks",Map.of("title","权限差异二","assignee_id",rid,"due_date","2099-01-01"));long second=db.count("SELECT id FROM tasks WHERE contract_id=? ORDER BY id DESC LIMIT 1",cid);
        assertEquals(200,call(admin,adminToken,"PATCH","/api/tasks/"+second,Map.of("status","approved","decision","管理员可处理")).status);
        assertEquals("approved",db.one("SELECT status FROM tasks WHERE id=?",second).get("status"));assertTrue(outsiderId>0);
    }

}
