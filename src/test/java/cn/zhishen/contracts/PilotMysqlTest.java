package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.io.ByteArrayOutputStream;
import java.sql.DriverManager;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_MYSQL_TESTS",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "app.pilot.enabled=true","app.pilot.client-id=client-a","app.pilot.admin-username=pilot_admin",
        "app.pilot.admin-password=PilotTest2026!!","app.demo.enabled=false","review.provider=mock","review.worker-enabled=false"})
class PilotMysqlTest {
    static java.nio.file.Path deletionJournal;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        clearTestData();
        registry.add("spring.datasource.url",()->System.getenv("TEST_DB_URL"));
        try{deletionJournal=java.nio.file.Files.createTempFile("pilot-test-deletions-",".jsonl");}
        catch(java.io.IOException error){throw new IllegalStateException(error);}
        registry.add("app.pilot.deletion-journal",()->deletionJournal.toString());
    }
    @AfterAll static void cleanup()throws Exception {clearTestData();if(deletionJournal!=null)java.nio.file.Files.deleteIfExists(deletionJournal);}
    private static void clearTestData() {
        String url=System.getenv("TEST_DB_URL");
        TestInstanceGuard.assertSafeTestInstance();
        try(var connection=DriverManager.getConnection(url,System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
            var statement=connection.createStatement()) {
            try(var result=statement.executeQuery("SELECT DATABASE()")) {
                assertTrue(result.next());assertEquals("zhishen_test",result.getString(1));
            }
            for(String table:new String[]{"review_worker_health","model_bill_records","model_cost_ledger","review_attempts",
                    "model_daily_usage","favorites","audit","sessions","notifications","comments","task_events",
                    "contract_members","tasks","review_requests","reports","contract_files","versions","contracts",
                    "projects","user_invitations","users","pilot_instance"}) statement.executeUpdate("DELETE FROM "+table);
        } catch(Exception error) { throw new IllegalStateException("Could not reset isolated pilot test schema",error); }
    }
    @LocalServerPort int port;
    @org.springframework.beans.factory.annotation.Autowired Db db;
    private final ObjectMapper mapper=new ObjectMapper();
    private final HttpClient client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL))
            .connectTimeout(Duration.ofSeconds(5)).build();
    private record Response(int status,JsonNode json) {}
    private Response request(String method,String path,Object body,String csrf)throws Exception {
        return request(client,method,path,body,csrf);
    }
    private Response request(HttpClient caller,String method,String path,Object body,String csrf)throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15));
        if(csrf!=null)builder.header("X-CSRF-Token",csrf);
        if(body!=null)builder.header("Content-Type","application/json");
        var publisher=body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body));
        var result=caller.send(builder.method(method,publisher).build(),HttpResponse.BodyHandlers.ofString());
        return new Response(result.statusCode(),mapper.readTree(result.body()));
    }
    private Response invitedMember(String username,String name,String role,String password,String csrf)throws Exception {
        var invited=request("POST","/api/invitations",Map.of("username",username,"name",name,"role",role),csrf);
        assertEquals(200,invited.status);
        assertEquals(200,request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",invited.json.path("invitation_token").asText(),"new_password",password),null).status);
        return invited;
    }
    private Response upload(String path,Map<String,String> fields,byte[] file,String csrf)throws Exception {
        String boundary="pilot-docx-boundary";
        var body=new ByteArrayOutputStream();
        for(var field:fields.entrySet())body.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+field.getKey()+"\"\r\n\r\n"+field.getValue()+"\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"pilot.docx\"\r\nContent-Type: application/vnd.openxmlformats-officedocument.wordprocessingml.document\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(file);body.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        var result=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                .header("X-CSRF-Token",csrf).header("Content-Type","multipart/form-data; boundary="+boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(),HttpResponse.BodyHandlers.ofString());
        return new Response(result.statusCode(),mapper.readTree(result.body()));
    }
    @Test void pilotRejectsWrongClientAndMockWhileAllowingManualExport()throws Exception {
        assertTrue(request("GET","/api/site-config",null,null).json.path("pilot_enabled").asBoolean());
        assertEquals(401,request("POST","/api/login",Map.of("username","demo","password","Demo2026!!"),null).status);
        var login=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null);
        assertEquals(200,login.status);String csrf=login.json.path("csrf").asText();
        var bootstrap=request("GET","/api/bootstrap",null,null);
        assertEquals("disabled",bootstrap.json.path("review").path("mode").asText());
        bootstrap.json.path("contracts").forEach(contract->assertEquals("client-a",contract.path("client_id").asText()));
        assertEquals(403,request("POST","/api/drafts/preview",Map.of("category","技术服务"),csrf).status);
        var body=Map.<String,Object>of("title","虚构试点合同","category","技术服务","content","虚构试点正文","authorization_reference","DEMO-AUTH-001");
        var draft=new java.util.HashMap<>(body);draft.put("client_id","client-a");draft.put("draft_template",DraftService.TEMPLATE);
        assertEquals(403,request("POST","/api/contracts",draft,csrf).status);
        assertEquals(400,request("POST","/api/contracts",body,csrf).status);
        var wrong=new java.util.HashMap<>(body);wrong.put("client_id","client-b");
        assertEquals(403,request("POST","/api/contracts",wrong,csrf).status);
        wrong.put("content","");assertEquals(403,request("POST","/api/contracts",wrong,csrf).status);
        wrong.put("content","虚构试点正文");
        wrong.put("client_id","client-a");
        wrong.put("category","其他");assertEquals(400,request("POST","/api/contracts",wrong,csrf).status);
        wrong.put("category","技术服务");wrong.remove("authorization_reference");assertEquals(400,request("POST","/api/contracts",wrong,csrf).status);
        wrong.put("authorization_reference","DEMO-AUTH-001");
        var created=request("POST","/api/contracts",wrong,csrf);assertEquals(200,created.status);
        long cid=created.json.path("id").asLong();
        var detail=request("GET","/api/contracts/"+cid,null,null);
        assertEquals("client-a",detail.json.path("contract").path("client_id").asText());
        assertEquals("manual",detail.json.path("contract").path("source_channel").asText());
        assertEquals("DEMO-AUTH-001",detail.json.path("contract").path("authorization_reference").asText());
        assertFalse(detail.json.path("contract").path("retention_until").asText().isBlank());
        long vid=detail.json.path("versions").get(0).path("id").asLong();
        assertEquals(403,request("POST","/api/contracts/"+cid+"/review",Map.of("version_id",vid),csrf).status);
        assertEquals(0,request("GET","/api/contracts/"+cid,null,null).json.path("reports").size());
        assertEquals(200,request("GET","/api/contracts/"+cid+"/versions/"+vid+"/export",null,null).status);
    }
    @Test void pilotDocxImportBindsClientAndPreservesSource()throws Exception {
        var login=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null);
        assertEquals(200,login.status);String csrf=login.json.path("csrf").asText();
        byte[] file;
        try(var document=new XWPFDocument();var output=new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText("虚构 DOCX 试点正文");document.write(output);file=output.toByteArray();
        }
        assertEquals(403,upload("/api/docx/preview",Map.of("client_id","client-b","category","技术服务",
                "authorization_reference","DEMO-AUTH-002"),file,csrf).status);
        assertEquals("CONTRACT_TYPE_UNSUPPORTED",upload("/api/docx/preview",Map.of("client_id","client-a","category","其他",
                "authorization_reference","DEMO-AUTH-002"),file,csrf).json.path("error").path("code").asText());
        assertEquals(400,upload("/api/docx/preview",Map.of("client_id","client-a","category","技术服务"),file,csrf).status);
        var preview=upload("/api/docx/preview",Map.of("client_id","client-a","category","技术服务",
                "authorization_reference","DEMO-AUTH-002"),file,csrf);
        assertEquals(200,preview.status);assertEquals("虚构 DOCX 试点正文",preview.json.path("content").asText());
        var fields=new java.util.HashMap<>(Map.of("title","虚构 DOCX 试点合同","category","技术服务",
                "sha256",preview.json.path("sha256").asText(),"client_id","client-b","authorization_reference","DEMO-AUTH-002"));
        assertEquals(403,upload("/api/docx/contracts",fields,file,csrf).status);
        fields.put("client_id","client-a");
        var created=upload("/api/docx/contracts",fields,file,csrf);assertEquals(200,created.status);
        long cid=created.json.path("id").asLong();
        var detail=request("GET","/api/contracts/"+cid,null,null);
        assertEquals("client-a",detail.json.path("contract").path("client_id").asText());
        assertEquals("docx",detail.json.path("contract").path("source_channel").asText());
        long vid=detail.json.path("versions").get(0).path("id").asLong();
        var source=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/docx/contracts/"+cid+"/versions/"+vid+"/source")).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200,source.statusCode());assertArrayEquals(file,source.body());
    }
    @Test void expiredPilotContractIsHiddenAndAdminCanPurgeItsVersions()throws Exception {
        var login=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null);
        String csrf=login.json.path("csrf").asText();
        var project=request("POST","/api/projects",Map.of("name","虚构到期项目","description",""),csrf);
        long pid=project.json.path("id").asLong();
        var created=request("POST","/api/contracts",Map.of("title","到期虚构合同","category","技术服务",
                "content","虚构正文","client_id","client-a","authorization_reference","DEMO-AUTH-003","project_id",pid),csrf);
        assertEquals(200,created.status);long cid=created.json.path("id").asLong();
        String recoveryId=request("GET","/api/contracts/"+cid,null,null).json.path("contract").path("recovery_id").asText();
        try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
            var statement=connection.prepareStatement("UPDATE contracts SET retention_until=? WHERE id=?")) {
            statement.setDate(1,java.sql.Date.valueOf(LocalDate.now().minusDays(1)));statement.setLong(2,cid);statement.executeUpdate();
        }
        assertEquals(404,request("GET","/api/contracts/"+cid,null,null).status);
        var bootstrap=request("GET","/api/bootstrap",null,null).json;
        bootstrap.path("contracts").forEach(row->assertNotEquals(cid,row.path("id").asLong()));
        for(var row:bootstrap.path("projects"))if(row.path("id").asLong()==pid)assertEquals(0,row.path("contract_count").asInt());
        var purge=request("POST","/api/admin/retention/purge",Map.of(),csrf);
        assertEquals(200,purge.status);assertTrue(purge.json.path("deleted").asInt()>=1);
        String journalBody=java.nio.file.Files.readString(deletionJournal);assertTrue(journalBody.contains(recoveryId));assertTrue(journalBody.contains("\"reason\":\"retention\""));
        try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
            var statement=connection.prepareStatement("SELECT COUNT(*) FROM versions WHERE contract_id=?")) {
            statement.setLong(1,cid);try(var result=statement.executeQuery()){result.next();assertEquals(0,result.getInt(1));}
        }
    }
    @Test void pilotDeletionPersistsIntentAndMissingJournalCannotDeleteAnotherContract()throws Exception {
        var login=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null);
        String csrf=login.json.path("csrf").asText();
        var data=Map.of("title","虚构删除日志测试","category","技术服务","content","仅虚构正文","client_id","client-a","authorization_reference","DEMO-AUTH-001");
        long first=request("POST","/api/contracts",data,csrf).json.path("id").asLong();
        String firstIdentity=(String)db.one("SELECT recovery_id FROM contracts WHERE id=?",first).get("recovery_id");
        assertEquals(200,request("DELETE","/api/contracts/"+first,null,csrf).status);
        assertTrue(java.nio.file.Files.readString(deletionJournal).contains(firstIdentity));
        long second=request("POST","/api/contracts",data,csrf).json.path("id").asLong();
        var offline=deletionJournal.resolveSibling(deletionJournal.getFileName()+".offline");
        java.nio.file.Files.move(deletionJournal,offline);
        try{
            var denied=request("DELETE","/api/contracts/"+second,null,csrf);assertEquals(503,denied.status);
            assertEquals("DELETION_JOURNAL_UNAVAILABLE",denied.json.path("error").path("code").asText());
            assertEquals(200,request("GET","/api/contracts/"+second,null,null).status);
            assertEquals(1,db.count("SELECT COUNT(*) FROM versions WHERE contract_id=?",second));
        }finally{java.nio.file.Files.move(offline,deletionJournal);}
        assertEquals(200,request("DELETE","/api/contracts/"+second,null,csrf).status);
    }
    @Test void adminResetPasswordRejectsWeakValuesAndReplacesCredentials()throws Exception {
        var admin=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null);
        String adminCsrf=admin.json.path("csrf").asText();
        var member=invitedMember("pilot_member","虚构成员","member","Initial2026!!",adminCsrf);
        assertEquals(200,member.status);long uid=member.json.path("id").asLong();
        var memberClient=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        var login=request(memberClient,"POST","/api/login",Map.of("username","pilot_member","password","Initial2026!!"),null);
        assertEquals(200,login.status);
        assertEquals(403,request(memberClient,"POST","/api/users/"+uid+"/reset-password",Map.of("new_password","Replacement2026!!"),login.json.path("csrf").asText()).status);
        admin=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null);
        adminCsrf=admin.json.path("csrf").asText();
        assertEquals(400,request("POST","/api/users/"+uid+"/reset-password",Map.of("new_password","short"),adminCsrf).status);
        assertEquals(200,request("POST","/api/users/"+uid+"/reset-password",Map.of("new_password","Replacement2026!!"),adminCsrf).status);
        assertEquals(401,request(memberClient,"GET","/api/me",null,null).status);
        assertEquals(401,request("POST","/api/login",Map.of("username","pilot_member","password","Initial2026!!"),null).status);
        assertEquals(200,request("POST","/api/login",Map.of("username","pilot_member","password","Replacement2026!!"),null).status);
    }
    @Test void legacyPilotRowsStopStartupBeforeTheWebServerListens()throws Exception {
        long cid;
        try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
            var statement=connection.prepareStatement("INSERT INTO contracts(owner_id,title,category,client_id,created_at,updated_at) SELECT id,'虚构遗留合同','技术服务','client-a',UTC_TIMESTAMP(),UTC_TIMESTAMP() FROM users WHERE username='pilot_admin'",java.sql.Statement.RETURN_GENERATED_KEYS)) {
            statement.executeUpdate();try(var keys=statement.getGeneratedKeys()){assertTrue(keys.next());cid=keys.getLong(1);}
        }
        try {
            assertStartupRejected("lack source");
        } finally {
            try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
                var statement=connection.prepareStatement("DELETE FROM contracts WHERE id=?")) {
                statement.setLong(1,cid);statement.executeUpdate();
            }
        }
    }
    @ParameterizedTest @ValueSource(strings={"required","reconciled"})
    void restoredDatabaseCannotListenBeforeSecurityReconciliation(String state)throws Exception {
        try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
            var statement=connection.prepareStatement("UPDATE pilot_instance SET recovery_state=?,recovery_reference='DEMO-RECOVERY-001',reconciled_at=UTC_TIMESTAMP() WHERE id=1")) {
            statement.setString(1,state);assertEquals(1,statement.executeUpdate());
        }
        try {assertStartupRejected(state.equals("required")?"requires security reconciliation":"Recovery security state is incomplete");}
        finally {
            try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
                var statement=connection.createStatement()) {
                statement.executeUpdate("UPDATE pilot_instance SET recovery_state='ready',recovery_reference=NULL,reconciled_at=NULL WHERE id=1");
            }
        }
    }
    @Test void restoredCredentialsCannotAuthorizeOrReactivateUntilReset()throws Exception {
        var admin=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null);
        String csrf=admin.json.path("csrf").asText();
        var created=invitedMember("recovery_member","虚构恢复成员","member","OriginalRecovery2026!!",csrf);
        assertEquals(200,created.status);long uid=created.json.path("id").asLong();
        var member=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        assertEquals(200,request(member,"POST","/api/login",Map.of("username","recovery_member","password","OriginalRecovery2026!!"),null).status);
        try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
            var statement=connection.prepareStatement("UPDATE users SET credential_reset_required=1 WHERE id=?")) {
            statement.setLong(1,uid);statement.executeUpdate();
        }
        assertEquals(401,request(member,"GET","/api/me",null,null).status);
        assertEquals(401,request(member,"POST","/api/login",Map.of("username","recovery_member","password","OriginalRecovery2026!!"),null).status);
        try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
            var statement=connection.prepareStatement("UPDATE users SET active=0 WHERE id=?")) {
            statement.setLong(1,uid);statement.executeUpdate();
        }
        assertEquals(409,request("PATCH","/api/users/"+uid,Map.of("active",true),csrf).status);
        assertEquals(409,request("POST","/api/users/"+uid+"/reset-password",Map.of("new_password","RecoveredMember2026!!"),csrf).status);
        var renewed=request("POST","/api/users/"+uid+"/invitation",Map.of(),csrf);assertEquals(200,renewed.status);
        assertEquals(200,request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",renewed.json.path("invitation_token").asText(),"new_password","RecoveredMember2026!!"),null).status);
        assertEquals(401,request(member,"POST","/api/login",Map.of("username","recovery_member","password","OriginalRecovery2026!!"),null).status);
        assertEquals(200,request(member,"POST","/api/login",Map.of("username","recovery_member","password","RecoveredMember2026!!"),null).status);
    }
    @Test void firstCredentialDeliveryRequiresAOneTimeInvitation()throws Exception {
        String csrf=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null).json.path("csrf").asText();
        assertEquals("INVITATION_REQUIRED",request("POST","/api/users",Map.of("username","blocked_initial","name","虚构成员","role","member","password","Shared2026!!"),csrf).json.path("error").path("code").asText());
        var payload=Map.of("username","invitation_owner","name","虚构受邀成员","role","member");
        assertEquals(401,request(HttpClient.newHttpClient(),"POST","/api/invitations",payload,null).status);
        assertEquals(403,request("POST","/api/invitations",payload,null).status);
        var invitation=request("POST","/api/invitations",payload,csrf);assertEquals(200,invitation.status);
        long uid=invitation.json.path("id").asLong();String secret=invitation.json.path("invitation_token").asText();assertTrue(secret.matches("[A-Za-z0-9_-]{43}"));
        try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
            var statement=connection.prepareStatement("SELECT i.token_hash,u.active,u.credential_reset_required FROM user_invitations i JOIN users u ON u.id=i.user_id WHERE u.id=?")) {
            statement.setLong(1,uid);try(var row=statement.executeQuery()){assertTrue(row.next());assertEquals(Values.sha(secret),row.getString(1));assertEquals(0,row.getInt(2));assertEquals(1,row.getInt(3));}
        }
        assertEquals(401,request(HttpClient.newHttpClient(),"POST","/api/login",Map.of("username","invitation_owner","password","Shared2026!!"),null).status);
        assertEquals(400,request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",secret,"new_password","short"),null).status);
        assertEquals(200,request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",secret,"new_password","OwnerChosen2026!!","role","admin"),null).status);
        assertEquals("INVITATION_INVALID",request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",secret,"new_password","Another2026!!"),null).json.path("error").path("code").asText());
        var member=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        var login=request(member,"POST","/api/login",Map.of("username","invitation_owner","password","OwnerChosen2026!!"),null);assertEquals(200,login.status);assertEquals("member",login.json.path("user").path("role").asText());
        assertEquals(403,request(member,"POST","/api/invitations",Map.of("username","forbidden_invite","name","虚构成员","role","admin"),login.json.path("csrf").asText()).status);
        String audit=mapper.writeValueAsString(request("GET","/api/audit",null,null).json);assertFalse(audit.contains(secret));assertFalse(audit.contains("OwnerChosen2026!!"));
    }
    @Test void expiredReissuedAndRevokedInvitationsCannotBeReplayed()throws Exception {
        String csrf=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null).json.path("csrf").asText();
        var invitation=request("POST","/api/invitations",Map.of("username","invitation_expiry","name","虚构过期成员","role","reviewer"),csrf);assertEquals(200,invitation.status);
        long uid=invitation.json.path("id").asLong();String old=invitation.json.path("invitation_token").asText();
        try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
            var statement=connection.prepareStatement("UPDATE user_invitations SET expires_at=DATE_SUB(UTC_TIMESTAMP(),INTERVAL 1 SECOND) WHERE user_id=?")) {statement.setLong(1,uid);statement.executeUpdate();}
        assertEquals("INVITATION_INVALID",request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",old,"new_password","OwnerExpiry2026!!"),null).json.path("error").path("code").asText());
        var renewed=request("POST","/api/users/"+uid+"/invitation",Map.of(),csrf);assertEquals(200,renewed.status);String next=renewed.json.path("invitation_token").asText();assertNotEquals(old,next);
        assertEquals(400,request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",old,"new_password","OwnerExpiry2026!!"),null).status);
        assertEquals(200,request("DELETE","/api/users/"+uid+"/invitation",null,csrf).status);
        assertEquals(400,request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",next,"new_password","OwnerExpiry2026!!"),null).status);
        renewed=request("POST","/api/users/"+uid+"/invitation",Map.of(),csrf);assertEquals(200,renewed.status);
        assertEquals(200,request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",renewed.json.path("invitation_token").asText(),"new_password","OwnerExpiry2026!!"),null).status);
        assertEquals(409,request("POST","/api/users/"+uid+"/invitation",Map.of(),csrf).status);
    }
    @Test void concurrentInvitationClaimsActivateExactlyOnce()throws Exception {
        String csrf=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null).json.path("csrf").asText();
        var invitation=request("POST","/api/invitations",Map.of("username","invitation_race","name","虚构并发成员","role","member"),csrf);assertEquals(200,invitation.status);
        String secret=invitation.json.path("invitation_token").asText();
        var barrier=new java.util.concurrent.CyclicBarrier(2);var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var futures=new java.util.ArrayList<java.util.concurrent.Future<Response>>();
            for(int i=0;i<2;i++){String password="ConcurrentOwner2026-"+i;futures.add(executor.submit(()->{barrier.await();return request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",secret,"new_password",password),null);}));}
            var statuses=new java.util.ArrayList<Integer>();for(var future:futures)statuses.add(future.get(20,java.util.concurrent.TimeUnit.SECONDS).status);
            java.util.Collections.sort(statuses);assertEquals(java.util.List.of(200,400),statuses);
            try(var connection=DriverManager.getConnection(System.getenv("TEST_DB_URL"),System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));
                var statement=connection.prepareStatement("SELECT COUNT(*) FROM audit WHERE user_id=? AND action='领取一次性邀请并设置密码'")) {statement.setLong(1,invitation.json.path("id").asLong());try(var row=statement.executeQuery()){assertTrue(row.next());assertEquals(1,row.getInt(1));}}
        } finally {executor.shutdownNow();}
    }
    @Test void pendingAccountCannotBypassInvitationWithAdministratorReset()throws Exception {
        String csrf=request("POST","/api/login",Map.of("username","pilot_admin","password","PilotTest2026!!"),null).json.path("csrf").asText();
        for(String action:java.util.List.of("disable","reset")) {
            var invitation=request("POST","/api/invitations",Map.of("username","invitation_"+action,"name","虚构停用成员","role","member"),csrf);assertEquals(200,invitation.status);
            long uid=invitation.json.path("id").asLong();
            if(action.equals("disable"))assertEquals(200,request("PATCH","/api/users/"+uid,Map.of("active",false),csrf).status);
            else {
                assertEquals(409,request("POST","/api/users/"+uid+"/reset-password",Map.of("new_password","AdministratorReset2026!!"),csrf).status);
                assertEquals(409,request("PATCH","/api/users/"+uid,Map.of("active",true),csrf).status);
                assertEquals(401,request(HttpClient.newHttpClient(),"POST","/api/login",Map.of("username","invitation_reset","password","AdministratorReset2026!!"),null).status);
            }
            assertEquals(action.equals("disable")?400:200,request(HttpClient.newHttpClient(),"POST","/api/invitations/accept",Map.of("token",invitation.json.path("invitation_token").asText(),"new_password","StaleOwner2026!!"),null).status);
        }
    }
    private void assertStartupRejected(String expected)throws Exception {
        var listening=new AtomicBoolean();var application=new SpringApplication(ContractApplication.class);
        application.addListeners((ApplicationListener<WebServerInitializedEvent>)event->listening.set(true));
        var error=assertThrows(Exception.class,()->application.run("--server.port=0","--app.pilot.enabled=true",
                "--app.pilot.client-id=client-a","--app.demo.enabled=false","--review.provider=mock",
                "--review.external-enabled=false","--review.worker-enabled=false",
                "--spring.datasource.url="+System.getenv("TEST_DB_URL"),
                "--spring.datasource.username="+System.getenv("DB_USER"),
                "--spring.datasource.password="+System.getenv("DB_PASSWORD")));
        boolean matched=false;for(Throwable cause=error;cause!=null;cause=cause.getCause())if(String.valueOf(cause.getMessage()).contains(expected))matched=true;
        assertTrue(matched,"Startup must fail for the intended safety gate");
        assertFalse(listening.get(),"Invalid pilot data must fail before the HTTP server starts");
    }
}
