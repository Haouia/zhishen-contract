package cn.zhishen.contracts.mcp;

import cn.zhishen.contracts.ApiException;
import cn.zhishen.contracts.Db;
import cn.zhishen.contracts.ModelSettings;
import cn.zhishen.contracts.PilotSettings;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Map;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class McpToolsTest {
    @Test
    void searchRejectsOversizeAndFractionalPageWithoutQueryingDatabase() {
        var db = new Db(new JdbcTemplate());
        var mapper = new ObjectMapper();
        var auth = new McpAuthorizationService(db, null, mapper);
        var tools = new McpTools(db, auth, null, mapper, null);
        var credential = Map.<String, Object>of("id", 1L, "role", "admin", "tools", "[\"search_contracts\"]", "scope", "{}");

        assertEquals("INVALID_REQUEST", assertThrows(ApiException.class,
                () -> tools.searchContracts(credential, Map.of("page_size", 51))).code());
        assertEquals("INVALID_REQUEST", assertThrows(ApiException.class,
                () -> tools.searchContracts(credential, Map.of("page", 1.5))).code());
    }

    @Test
    void readVersionAcceptsUnprefixedVersionId() {
        var db = new Db(new JdbcTemplate()) {
            @Override public Map<String, Object> one(String sql, Object... args) {
                return Map.of("id", 9L, "number", 1L, "content", "第一段\n第二段", "note", "初始版本", "created_at", "2026-10-22");
            }
        };
        var mapper = new ObjectMapper();
        var auth = new McpAuthorizationService(db, null, mapper) {
            @Override public void requireTool(Map<String, Object> credential, String tool) { }
            @Override public void requireBody(Map<String, Object> credential) { }
            @Override public void requireScope(Map<String, Object> credential, long id, Object projectId) { }
            @Override public Map<String, Object> access(Map<String, Object> credential, long id, boolean edit) {
                return Map.of("title", "测试合同", "project_id", 1L);
            }
        };
        var result = new McpTools(db, auth, null, mapper, null).readContractVersion(Map.of(),
                Map.of("contract_id", 3L, "version_id", 9L));
        assertEquals(9L, result.get("version_id"));
        assertEquals(2, ((java.util.List<?>) result.get("paragraphs")).size());
        assertEquals(9L, new McpTools(db, auth, null, mapper, null).readContractVersion(Map.of(),
                Map.of("contract_id", 3L, "version_no", 1L)).get("version_id"));
    }

    @Test
    void pilotListsStayWithinConfiguredClient() {
        class CaptureDb extends Db {
            String sql;
            Object[] args;
            CaptureDb() { super(new JdbcTemplate()); }
            @Override public long count(String query, Object... values) { sql = query; args = values; return 0; }
            @Override public List<Map<String, Object>> all(String query, Object... values) { return List.of(); }
        }
        var db = new CaptureDb();
        var mapper = new ObjectMapper();
        var pilot = new PilotSettings(true, "client-a", false,
                new ModelSettings("mock", null, "", "", false, false, null, null, 0, 0), "技术服务", 90, false);
        var authorization = new McpAuthorizationService(db, null, mapper);
        var tools = new McpTools(db, authorization, null, mapper, pilot);
        var credential = Map.<String, Object>of("id", 1L, "role", "admin",
                "tools", "[\"search_contracts\",\"list_review_tasks\"]", "scope", "{}");
        tools.searchContracts(credential, Map.of("project_id", 5L));
        assertTrue(db.sql.contains("c.client_id=?"));
        assertEquals("client-a", db.args[0]);
        assertTrue(db.sql.contains("c.project_id=?"));
        assertEquals(5L, db.args[1]);
        tools.listTasks(credential, Map.of());
        assertTrue(db.sql.contains("c.client_id=?"));
        assertEquals("client-a", db.args[0]);
    }
}
