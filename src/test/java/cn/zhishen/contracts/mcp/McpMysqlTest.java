package cn.zhishen.contracts.mcp;

import cn.zhishen.contracts.ApiException;
import cn.zhishen.contracts.Db;
import cn.zhishen.contracts.TestInstanceGuard;
import cn.zhishen.contracts.Values;
import cn.zhishen.contracts.ReviewService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import jakarta.servlet.http.Cookie;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfEnvironmentVariable(named = "RUN_MCP_MYSQL_TESTS", matches = "true")
@SpringBootTest(properties = {"app.mcp.m1-enabled=true", "app.demo.enabled=false", "review.provider=mock",
        "review.worker-enabled=false"})
@AutoConfigureMockMvc
class McpMysqlTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        TestInstanceGuard.assertSafeTestInstance();
        properties.add("spring.datasource.url", () -> System.getenv("TEST_DB_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("DB_PASSWORD"));
    }

    @Autowired Db db;
    @Autowired McpAuthorizationService authorizations;
    @Autowired McpController controller;
    @Autowired MockMvc http;
    @Autowired ObjectMapper mapper;
    @Autowired ReviewService review;

    @Test @Transactional
    void onlyScopedContractsAreReadableAndEveryCallIsAudited() {
        long uid = user();
        long first = contract(uid), second = contract(uid);
        long version = db.insert("INSERT INTO versions(contract_id,number,content,note,created_at) VALUES(?,1,?,?,?)",
                first, "虚构甲方与虚构乙方。\n虚构付款条款。", "测试版本", Db.now());
        String session = session(uid);
        var credential = authorizations.create(userRow(uid), session, Map.of(
                "client_label", "MCP 集成测试", "purpose", "仅验证授权范围", "tools", List.of("search_contracts", "read_contract_version"),
                "scope", Map.of("contract_ids", List.of(first)), "metadata_only", false, "body_enabled", true));
        String token = (String) credential.get("token");
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);

        var search = controller.search(request, Map.of());
        assertEquals(1L, search.get("total"));
        assertEquals(first, ((Number) ((Map<?, ?>) ((List<?>) search.get("items")).getFirst()).get("contract_id")).longValue());
        var read = controller.readVersion(request, first, version, Map.of());
        assertEquals(2, ((List<?>) read.get("paragraphs")).size());
        assertEquals("MCP_SCOPE_DENIED", assertThrows(ApiException.class,
                () -> controller.readVersion(request, second, version, Map.of())).code());
        assertEquals(3L, db.count("SELECT COUNT(*) FROM mcp_audit WHERE authorization_id=?", credential.get("id")));
        assertEquals(0L, db.count("SELECT COUNT(*) FROM mcp_audit WHERE authorization_id=? AND target_ref LIKE '%虚构%'", credential.get("id")));
    }

    @Test @Transactional
    void revokeAndSessionExitInvalidateImmediately() {
        long uid = user();
        String session = session(uid);
        var input = Map.of("client_label", "MCP 集成测试", "purpose", "验证失效", "tools", List.of("search_contracts"));
        var first = authorizations.create(userRow(uid), session, input);
        String firstToken = "Bearer " + first.get("token");
        assertNotNull(authorizations.authorize(firstToken));
        authorizations.revoke(userRow(uid), ((Number) first.get("id")).longValue());
        assertEquals("MCP_AUTH_INVALID", assertThrows(ApiException.class,
                () -> authorizations.authorize(firstToken)).code());

        var second = authorizations.create(userRow(uid), session, input);
        String secondToken = "Bearer " + second.get("token");
        db.update("DELETE FROM sessions WHERE token=?", Values.sha(session));
        assertEquals("MCP_AUTH_INVALID", assertThrows(ApiException.class,
                () -> authorizations.authorize(secondToken)).code());

        String freshSession = session(uid);
        var third = authorizations.create(userRow(uid), freshSession, input);
        String thirdToken = "Bearer " + third.get("token");
        db.update("UPDATE users SET active=0 WHERE id=?", uid);
        assertEquals("MCP_AUTH_INVALID", assertThrows(ApiException.class,
                () -> authorizations.authorize(thirdToken)).code());
        db.update("UPDATE users SET active=1,recovery_id=UUID() WHERE id=?", uid);
        assertEquals("MCP_AUTH_INVALID", assertThrows(ApiException.class,
                () -> authorizations.authorize(thirdToken)).code());

        var fourth = authorizations.create(userRow(uid), freshSession, input);
        String fourthToken = "Bearer " + fourth.get("token");
        db.update("UPDATE mcp_authorizations SET expires_at=DATE_SUB(UTC_TIMESTAMP(),INTERVAL 1 SECOND) WHERE id=?", fourth.get("id"));
        assertEquals("MCP_AUTH_INVALID", assertThrows(ApiException.class,
                () -> authorizations.authorize(fourthToken)).code());
    }

    @Test @Transactional
    void localHttpRequiresCsrfForIssuanceAndBearerForReading() throws Exception {
        http.perform(get("/mcp-admin.html").header("Host", "127.0.0.1:8086")
                .with(r -> { r.setLocalPort(8086); return r; })).andExpect(status().isOk());
        long uid = user();
        long cid = contract(uid);
        String session = session(uid);
        String csrf = String.valueOf(db.one("SELECT csrf FROM sessions WHERE token=?", Values.sha(session)).get("csrf"));
        String payload = mapper.writeValueAsString(Map.of("client_label", "本机测试", "purpose", "验证 HTTP 接线",
                "tools", List.of("search_contracts"), "scope", Map.of("contract_ids", List.of(cid))));
        var issue = post("/api/mcp/authorizations").cookie(new Cookie("session", session))
                .header("Host", "127.0.0.1:8086").header("Origin", "http://127.0.0.1:8086")
                .with(r -> { r.setLocalPort(8086); return r; })
                .contentType("application/json").content(payload);
        http.perform(issue).andExpect(status().isForbidden());
        var issued = http.perform(post("/api/mcp/authorizations").cookie(new Cookie("session", session))
                .header("Host", "127.0.0.1:8086").header("Origin", "http://127.0.0.1:8086")
                .header("X-CSRF-Token", csrf).with(r -> { r.setLocalPort(8086); return r; })
                .contentType("application/json").content(payload)).andExpect(status().isOk()).andReturn();
        String token = mapper.readTree(issued.getResponse().getContentAsString()).path("token").asText();
        assertTrue(token.length() >= 32);
        var listing = http.perform(get("/api/mcp/authorizations").cookie(new Cookie("session", session))
                .header("Host", "127.0.0.1:8086").with(r -> { r.setLocalPort(8086); return r; }))
                .andExpect(status().isOk()).andReturn();
        assertFalse(listing.getResponse().getContentAsString().contains(token));
        assertFalse(listing.getResponse().getContentAsString().contains("token_hash"));
        var result = http.perform(post("/api/integrations/mcp/search/contracts")
                .header("Host", "127.0.0.1:8086").header("Authorization", "Bearer " + token)
                .with(r -> { r.setLocalPort(8086); return r; })
                .contentType("application/json").content("{}"))
                .andExpect(status().isOk()).andReturn();
        assertEquals(1, mapper.readTree(result.getResponse().getContentAsString()).path("total").asInt());
        assertEquals(1L, db.count("SELECT COUNT(*) FROM mcp_audit WHERE authorization_id=?", mapper.readTree(issued.getResponse().getContentAsString()).path("id").asLong()));
    }

    @Test @Transactional
    void savedReportTasksAndDiffAreReadWithoutModelCalls() {
        long uid = user(), cid = contract(uid);
        String source = review.sampleContent("A");
        long first = db.insert("INSERT INTO versions(contract_id,number,content,note,created_at) VALUES(?,1,?,?,?)",
                cid, source, "虚构初稿", Db.now());
        long second = db.insert("INSERT INTO versions(contract_id,number,content,note,created_at) VALUES(?,2,?,?,?)",
                cid, source + "\n虚构补充条款。", "虚构修订", Db.now());
        db.insert("INSERT INTO reports(contract_id,version_id,output,sample_id,created_at) VALUES(?,?,?,?,?)",
                cid, first, review.json(review.output(source)), "A", Db.now());
        db.insert("INSERT INTO tasks(contract_id,version_id,assignee_id,creator_id,title,due_date,created_at) VALUES(?,?,?,?,?,?,?)",
                cid, first, uid, uid, "虚构复核任务", java.sql.Date.valueOf("2026-10-25"), Db.now());
        var grant = authorizations.create(userRow(uid), session(uid), Map.of("client_label", "本机集成测试", "purpose", "仅读已保存记录",
                "tools", List.of("get_review_result", "list_review_tasks", "compare_versions", "read_legal_source"),
                "scope", Map.of("contract_ids", List.of(cid)), "metadata_only", false,
                "body_enabled", true, "reports_enabled", true));
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + grant.get("token"));

        var report = controller.report(request, Map.of("contract_id", cid));
        assertEquals("mock", report.get("mode"));
        assertEquals("mock", report.get("provider"));
        assertEquals("mock-v1", report.get("prompt_version"));
        assertEquals(1L, controller.tasks(request, Map.of()).get("total"));
        var diff = controller.compare(request, cid, Map.of("base_version_id", first, "target_version_id", second));
        assertEquals(1, ((Map<?, ?>) diff.get("summary")).get("added"));
        assertEquals("MCP_LEGAL_UNAVAILABLE", assertThrows(ApiException.class,
                () -> controller.legal(request, Map.of("source_id", 1L))).code());
        assertEquals(4L, db.count("SELECT COUNT(*) FROM mcp_audit WHERE authorization_id=?", grant.get("id")));
        assertEquals(1L, db.count("SELECT COUNT(*) FROM mcp_audit WHERE authorization_id=? AND status='UNAVAILABLE'", grant.get("id")));
    }

    @Test @Transactional
    void searchPagesDoNotOverlapAndTreatQueryAsData() {
        long uid = user();
        Set<Long> expected = Set.of(contract(uid), contract(uid), contract(uid));
        var grant = authorizations.create(userRow(uid), session(uid), Map.of("client_label", "MCP 分页测试", "purpose", "验证分页和查询边界",
                "tools", List.of("search_contracts"), "scope", Map.of("contract_ids", expected)));
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + grant.get("token"));

        var first = controller.search(request, Map.of("page", 1, "page_size", 2));
        var second = controller.search(request, Map.of("page", 2, "page_size", 2));
        assertEquals(3L, first.get("total"));
        assertEquals(3L, second.get("total"));
        Set<Long> found = new java.util.HashSet<>();
        for (var page : List.of(first, second))
            for (Object item : (List<?>) page.get("items"))
                assertTrue(found.add(((Number) ((Map<?, ?>) item).get("contract_id")).longValue()));
        assertEquals(expected, found);
        assertEquals(0L, controller.search(request, Map.of("query", "' OR 1=1 --")).get("total"));
    }

    @Test @Transactional
    void crossUserObjectLookupIsIndistinguishableAndPasswordResetRevokesBearer() throws Exception {
        long uid = user(), other = user(), foreignContract = contract(other);
        long version = db.insert("INSERT INTO versions(contract_id,number,content,note,created_at) VALUES(?,1,?,?,?)",
                foreignContract, "虚构第三方正文", "测试", Db.now());
        String memberSession = session(uid);
        var grant = authorizations.create(userRow(uid), memberSession, Map.of("client_label", "MCP 越权测试", "purpose", "验证一致错误和重置",
                "tools", List.of("read_contract_version"), "metadata_only", false, "body_enabled", true));
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + grant.get("token"));
        var forbidden = assertThrows(ApiException.class, () -> controller.readVersion(request, foreignContract, version, Map.of()));
        var missing = assertThrows(ApiException.class, () -> controller.readVersion(request, 99999999L, version, Map.of()));
        assertEquals("MCP_OBJECT_UNAVAILABLE", forbidden.code());
        assertEquals(forbidden.code(), missing.code());
        assertEquals(forbidden.status(), missing.status());

        long admin = db.insert("INSERT INTO users(username,name,password,role,created_at) VALUES(?,?,?,?,?)",
                "mcp_admin_" + Values.token().substring(0, 18), "虚构管理员", "unused", "admin", Db.now());
        String adminSession = session(admin);
        String csrf = String.valueOf(db.one("SELECT csrf FROM sessions WHERE token=?", Values.sha(adminSession)).get("csrf"));
        http.perform(post("/api/users/{id}/reset-password", uid).cookie(new Cookie("session", adminSession))
                .header("Host", "127.0.0.1:8086").header("Origin", "http://127.0.0.1:8086")
                .header("X-CSRF-Token", csrf).with(r -> { r.setLocalPort(8086); return r; })
                .contentType("application/json").content("{\"new_password\":\"McpReset2026Only\"}"))
                .andExpect(status().isOk());
        assertEquals("MCP_AUTH_INVALID", assertThrows(ApiException.class,
                () -> authorizations.authorize("Bearer " + grant.get("token"))).code());
    }

    @Test @Transactional
    void nearFutureExpiryIsEnforcedWithoutRestart() throws InterruptedException {
        long uid = user();
        var grant = authorizations.create(userRow(uid), session(uid), Map.of("client_label", "MCP 到期测试", "purpose", "验证到期实时生效",
                "tools", List.of("search_contracts")));
        String bearer = "Bearer " + grant.get("token");
        db.update("UPDATE mcp_authorizations SET expires_at=DATE_ADD(UTC_TIMESTAMP(),INTERVAL 2 SECOND) WHERE id=?", grant.get("id"));
        assertNotNull(authorizations.authorize(bearer));
        Thread.sleep(2500);
        assertEquals("MCP_AUTH_INVALID", assertThrows(ApiException.class, () -> authorizations.authorize(bearer)).code());
    }

    private long user() {
        return db.insert("INSERT INTO users(username,name,password,role,created_at) VALUES(?,?,?,?,?)",
                "mcp_test_" + Values.token().substring(0, 18), "虚构 MCP 测试用户", "unused", "member", Db.now());
    }
    private Map<String, Object> userRow(long uid) { return db.one("SELECT * FROM users WHERE id=?", uid); }
    private String session(long uid) {
        String token = Values.token();
        db.update("INSERT INTO sessions(token,user_id,csrf,expires) VALUES(?,?,?,?)", Values.sha(token), uid, Values.token(),
                Instant.now().getEpochSecond() + 3600);
        return token;
    }
    private long contract(long uid) {
        return db.insert("INSERT INTO contracts(owner_id,title,category,created_at,updated_at) VALUES(?,?,?,?,?)",
                uid, "虚构 MCP 测试合同", "技术服务", Db.now(), Db.now());
    }
}
