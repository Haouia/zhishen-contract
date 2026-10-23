package cn.zhishen.contracts.mcp;

import cn.zhishen.contracts.ContractService;
import cn.zhishen.contracts.Db;
import cn.zhishen.contracts.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

class McpAuthorizationServiceTest {
    @Test
    void bearerAuthorizationKeepsAuthorizationIdSeparateFromUserId() {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", 41L);
        row.put("user_id", 7L);
        row.put("user_active", 1L);
        row.put("credential_reset_required", 0L);
        row.put("user_recovery_id", "recovery");
        row.put("current_recovery_id", "recovery");
        row.put("session_alive", 1L);
        row.put("token_hash", "secret");
        row.put("session_token_hash", "session");
        row.put("tools", "[\"search_contracts\"]");
        TestDb db = new TestDb(row);
        var service = new McpAuthorizationService(db, new ContractService(db, null, null, null), new ObjectMapper());

        var auth = service.authorize("Bearer abcdefghijklmnopqrstuvwxyzABCDEFGH");

        assertEquals(7L, auth.get("id"));
        assertEquals(41L, auth.get("authorization_id"));
        assertFalse(auth.containsKey("token_hash"));
        assertFalse(auth.containsKey("session_token_hash"));
        assertTrue(db.updateSql.startsWith("UPDATE mcp_authorizations"));
        assertEquals(41L, db.updateArgs[1]);
    }

    @Test
    void invalidScopeFailsClosedAndMetadataModeDeniesContent() {
        var db = new TestDb(Map.of());
        var service = new McpAuthorizationService(db, new ContractService(db, null, null, null), new ObjectMapper());
        var auth = new LinkedHashMap<String, Object>();
        auth.put("scope", "not json");
        auth.put("metadata_only", 1);
        auth.put("body_enabled", 1);
        auth.put("reports_enabled", 1);
        assertEquals("MCP_SCOPE_DENIED", assertThrows(ApiException.class,
                () -> service.rangeWhere(auth, new ArrayList<>(), "c")).code());
        assertEquals("MCP_CAPABILITY_DENIED", assertThrows(ApiException.class, () -> service.requireBody(auth)).code());
        assertEquals("MCP_CAPABILITY_DENIED", assertThrows(ApiException.class, () -> service.requireReports(auth)).code());
        assertEquals("INVALID_REQUEST", assertThrows(ApiException.class, () -> service.create(
                Map.of("id", 7L), "session", Map.of("client_label", "test", "purpose", "test",
                        "tools", java.util.List.of("search_contracts"), "metadata_only", true,
                        "body_enabled", true))).code());
    }

    private static final class TestDb extends Db {
        private final Map<String, Object> row;
        private String updateSql;
        private Object[] updateArgs;
        private TestDb(Map<String, Object> row) {
            super(new JdbcTemplate());
            this.row = row;
        }
        @Override public Map<String, Object> one(String sql, Object... args) { return row; }
        @Override public int update(String sql, Object... args) {
            updateSql = sql;
            updateArgs = args;
            return 1;
        }
    }
}
