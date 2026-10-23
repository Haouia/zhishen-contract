package cn.zhishen.contracts.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.*;
import cn.zhishen.contracts.ApiException;
import cn.zhishen.contracts.Db;
import cn.zhishen.contracts.ContractService;
import static cn.zhishen.contracts.Values.*;

/**
 * M1 受限凭证授权（docs/33 §3.2 后端授权）。
 * 凭证仅首次显示、服务端存摘要；默认有效期 1 小时且不超过创建会话；
 * 权限 = 用户当前权限 ∩ 授权工具能力 ∩ 选定数据范围；
 * 撤销/到期/停用/密码重置/创建会话退出/数据库恢复后立即失效（校验联查 sessions 存活 + recovery_id 比对）。
 */
@Service
public class McpAuthorizationService {
    public static final List<String> TOOLS = List.of(
            "search_contracts", "read_contract_version", "get_review_result",
            "list_review_tasks", "compare_versions", "read_legal_source");
    public static final String WARNING = "凭证仅显示这一次，请立即复制保存。数据将交给所选外部客户端；"
            + "客户端名称只是用途标签，不是已验证的客户端身份；撤销授权可以停止后续读取，无法删除客户端已保存的副本。";
    private final Db db;
    private final ContractService contracts;
    private final ObjectMapper mapper;
    public McpAuthorizationService(Db db, ContractService contracts, ObjectMapper mapper) {
        this.db = db;
        this.contracts = contracts;
        this.mapper = mapper;
    }
    public Map<String, Object> list(Map<String, Object> user) {
        boolean admin = "admin".equals(user.get("role"));
        List<Map<String, Object>> rows = admin
                ? db.all("SELECT a.*,u.username user_name FROM mcp_authorizations a JOIN users u ON u.id=a.user_id ORDER BY a.id DESC LIMIT 200")
                : db.all("SELECT a.*,u.username user_name FROM mcp_authorizations a JOIN users u ON u.id=a.user_id WHERE a.user_id=? ORDER BY a.id DESC LIMIT 200", user.get("id"));
        rows.forEach(r -> { r.remove("token_hash"); r.remove("session_token_hash"); r.remove("user_recovery_id"); });
        return Map.of("authorizations", rows);
    }
    public Map<String, Object> create(Map<String, Object> user, String sessionToken, Map<String, Object> d) {
        String label = text(d, "client_label", 120, true);
        String purpose = text(d, "purpose", 500, true);
        List<String> tools = requestedTools(d);
        JsonNode scope = scope(user, d);
        boolean metadataOnly = flag(d, "metadata_only", true);
        boolean bodyEnabled = flag(d, "body_enabled", false);
        boolean reportsEnabled = flag(d, "reports_enabled", false);
        if (metadataOnly && (bodyEnabled || reportsEnabled))
            throw new ApiException(400, "仅元数据模式不能同时开放正文或报告");
        long uid = num(user.get("id"));
        var session = db.one("SELECT expires FROM sessions WHERE token=?", sha(sessionToken));
        if (session == null) throw new ApiException(401, "UNAUTHENTICATED", "登录已过期，请重新登录");
        long now = Instant.now().getEpochSecond();
        long sessionExpires = num(session.get("expires"));
        long expiresAt = Math.min(now + 3600, sessionExpires);
        if (expiresAt <= now) throw new ApiException(401, "UNAUTHENTICATED", "登录会话已到期，请重新登录后创建授权");
        String token = token();
        long id = db.insert("INSERT INTO mcp_authorizations(user_id,user_recovery_id,session_token_hash,client_label,purpose,token_hash,tools,scope,"
                + "metadata_only,body_enabled,reports_enabled,proposals_enabled,expires_at,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,0,?,?)",
                uid, user.get("recovery_id"), sha(sessionToken), label, purpose, sha(token), mapper.valueToTree(tools).toString(), scope.toString(),
                metadataOnly ? 1 : 0, bodyEnabled ? 1 : 0, reportsEnabled ? 1 : 0,
                java.sql.Timestamp.from(Instant.ofEpochSecond(expiresAt)), Db.now());
        db.audit(uid, "创建 MCP 授权", id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("client_label", label);
        result.put("purpose", purpose);
        result.put("tools", tools);
        result.put("scope", scope);
        result.put("metadata_only", metadataOnly);
        result.put("body_enabled", bodyEnabled);
        result.put("reports_enabled", reportsEnabled);
        result.put("expires_at", Instant.ofEpochSecond(expiresAt).toString());
        result.put("token", token);
        result.put("warning", WARNING);
        return result;
    }
    public Map<String, Object> revoke(Map<String, Object> user, long id) {
        boolean admin = "admin".equals(user.get("role"));
        long uid = num(user.get("id"));
        var row = admin ? db.one("SELECT id,user_id FROM mcp_authorizations WHERE id=?", id)
                : db.one("SELECT id,user_id FROM mcp_authorizations WHERE id=? AND user_id=?", id, uid);
        if (row == null) throw new ApiException(404, "NOT_FOUND", "授权不存在或无权操作");
        db.update("UPDATE mcp_authorizations SET revoked_at=?,revoked_by=? WHERE id=? AND revoked_at IS NULL", Db.now(), uid, id);
        db.audit(uid, "撤销 MCP 授权", id);
        return ok();
    }
    /** 校验 Bearer 凭证并返回授权行（含用户字段）。失败一律 401 MCP_AUTH_INVALID，不泄露具体原因。 */
    public Map<String, Object> authorize(String bearer) {
        String token = bearerToken(bearer);
        if (token == null) throw new ApiException(401, "MCP_AUTH_INVALID", "凭证无效、已过期或已撤销");
        long now = Instant.now().getEpochSecond();
        var row = db.one("SELECT a.*,u.username,u.name,u.role,u.active user_active,u.credential_reset_required,u.recovery_id current_recovery_id,"
                + "(SELECT COUNT(*) FROM sessions s WHERE s.token=a.session_token_hash AND s.expires>?) session_alive "
                + "FROM mcp_authorizations a JOIN users u ON u.id=a.user_id "
                + "WHERE a.token_hash=? AND a.revoked_at IS NULL AND a.expires_at>UTC_TIMESTAMP()", now, sha(token));
        if (row == null || num(row.get("user_active")) != 1 || num(row.get("credential_reset_required")) != 0
                || !Objects.equals(row.get("user_recovery_id"), row.get("current_recovery_id")) || num(row.get("session_alive")) != 1)
            throw new ApiException(401, "MCP_AUTH_INVALID", "凭证无效、已过期或已撤销");
        row.remove("token_hash");
        row.remove("session_token_hash");
        row.put("authorization_id", row.get("id"));
        row.put("id", row.get("user_id"));
        db.update("UPDATE mcp_authorizations SET last_used_at=? WHERE id=?", Db.now(), row.get("authorization_id"));
        return row;
    }
    public void requireTool(Map<String, Object> auth, String tool) {
        if (!authorizedTools(auth).contains(tool))
            throw new ApiException(403, "MCP_CAPABILITY_DENIED", "该授权未包含工具 " + tool);
    }
    public void requireBody(Map<String, Object> auth) {
        if (num(auth.get("metadata_only")) != 0 || num(auth.get("body_enabled")) != 1)
            throw new ApiException(403, "MCP_CAPABILITY_DENIED", "该授权未开放正文读取");
    }
    public void requireReports(Map<String, Object> auth) {
        if (num(auth.get("metadata_only")) != 0 || num(auth.get("reports_enabled")) != 1)
            throw new ApiException(403, "MCP_CAPABILITY_DENIED", "该授权未开放报告读取");
    }
    public void requireScope(Map<String, Object> auth, long cid, Object projectId) {
        JsonNode scope = parse(auth.get("scope"));
        JsonNode contracts = scope.path("contract_ids");
        if (contracts.isArray() && contracts.size() > 0) {
            boolean hit = false;
            for (JsonNode n : contracts) if (n.isNumber() && n.asLong() == cid) { hit = true; break; }
            if (!hit) throw new ApiException(403, "MCP_SCOPE_DENIED", "对象不在授权数据范围内");
        }
        JsonNode projects = scope.path("project_ids");
        if (projects.isArray() && projects.size() > 0) {
            boolean hit = false;
            if (projectId instanceof Number pn) {
                long pid = pn.longValue();
                for (JsonNode n : projects) if (n.isNumber() && n.asLong() == pid) { hit = true; break; }
            }
            if (!hit) throw new ApiException(403, "MCP_SCOPE_DENIED", "对象不在授权数据范围内");
        }
    }
    /** 生成 search/list 类查询的范围过滤片段（参数化 IN）。alias 为合同别名（c）。 */
    public String rangeWhere(Map<String, Object> auth, List<Object> args, String alias) {
        JsonNode scope = parse(auth.get("scope"));
        StringBuilder out = new StringBuilder();
        appendIn(out, args, scope.path("contract_ids"), alias + ".id");
        appendIn(out, args, scope.path("project_ids"), alias + ".project_id");
        return out.toString();
    }
    private void appendIn(StringBuilder out, List<Object> args, JsonNode list, String column) {
        if (!list.isArray() || list.size() == 0) return;
        out.append(" AND ").append(column).append(" IN (");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) out.append(",");
            out.append("?");
            args.add(list.get(i).asLong());
        }
        out.append(")");
    }
    private static String bearerToken(String header) {
        if (header == null || !header.startsWith("Bearer ")) return null;
        String token = header.substring(7).strip();
        if (token.isEmpty() || !token.matches("[A-Za-z0-9_-]{32,64}")) return null;
        return token;
    }
    private List<String> authorizedTools(Map<String, Object> auth) {
        try { return mapper.readValue(String.valueOf(auth.get("tools")), mapper.getTypeFactory().constructCollectionType(List.class, String.class)); }
        catch (Exception e) { return List.of(); }
    }
    private List<String> requestedTools(Map<String, Object> d) {
        Object value = d.get("tools");
        if (!(value instanceof List<?> list) || list.isEmpty() || list.size() > TOOLS.size())
            throw new ApiException(400, "请选择 1–6 项工具能力");
        Set<String> unique = new TreeSet<>();
        for (Object item : list) {
            if (!(item instanceof String s) || !TOOLS.contains(s) || !unique.add(s))
                throw new ApiException(400, "工具能力清单无效或重复");
        }
        return new ArrayList<>(unique);
    }
    private JsonNode scope(Map<String, Object> user, Map<String, Object> d) {
        long uid = num(user.get("id"));
        Object value = d.get("scope");
        JsonNode node;
        try {
            node = value == null ? mapper.createObjectNode() : mapper.valueToTree(value);
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "scope 格式错误");
        }
        if (!node.isObject()) throw new ApiException(400, "scope 必须是对象");
        node.fieldNames().forEachRemaining(key -> {
            if (!Set.of("contract_ids", "project_ids").contains(key)) throw new ApiException(400, "scope 字段不支持");
        });
        if (node.has("contract_ids") && !node.get("contract_ids").isNull()) {
            JsonNode ids = node.get("contract_ids");
            if (!ids.isArray() || ids.size() == 0 || ids.size() > 100) throw new ApiException(400, "合同范围须为 1–100 个编号");
            for (JsonNode n : ids) {
                if (!n.isIntegralNumber() || !n.canConvertToLong() || n.asLong() < 1) throw new ApiException(400, "合同编号必须为正整数");
                long cid = n.asLong();
                var c = "admin".equals(user.get("role"))
                        ? db.one("SELECT c.id,c.project_id FROM contracts c WHERE c.id=? AND " + ContractService.activeScope(), cid)
                        : db.one("SELECT c.id,c.project_id FROM contracts c WHERE c.id=? AND " + ContractService.readScope(), cid, uid, uid, uid);
                if (c == null) throw new ApiException(400, "合同 " + cid + " 不存在或当前无访问权限，不能纳入授权范围");
            }
        }
        if (node.has("project_ids") && !node.get("project_ids").isNull()) {
            JsonNode ids = node.get("project_ids");
            if (!ids.isArray() || ids.size() == 0 || ids.size() > 100) throw new ApiException(400, "项目范围须为 1–100 个编号");
            for (JsonNode n : ids) {
                if (!n.isIntegralNumber() || !n.canConvertToLong() || n.asLong() < 1) throw new ApiException(400, "项目编号必须为正整数");
                long pid = n.asLong();
                if (db.one("SELECT id FROM projects WHERE id=? AND (owner_id=? OR ?='admin')", pid, uid, user.get("role")) == null)
                    throw new ApiException(400, "项目 " + pid + " 不存在或当前无权限，不能纳入授权范围");
            }
        }
        return node;
    }
    private JsonNode parse(Object value) {
        try {
            JsonNode node = mapper.readTree(String.valueOf(value));
            if (node != null && node.isObject()) return node;
        } catch (Exception ignored) { }
        throw new ApiException(403, "MCP_SCOPE_DENIED", "授权范围无效");
    }
    private static boolean flag(Map<String, Object> data, String key, boolean fallback) {
        Object value = data.get(key);
        if (value == null && !data.containsKey(key)) return fallback;
        if (value instanceof Boolean enabled) return enabled;
        throw new ApiException(400, key + " 必须是布尔值");
    }
    /** 一致对外：对象不存在或无权访问统一映射。 */
    public Map<String, Object> access(Map<String, Object> auth, long cid, boolean edit) {
        try {
            return contracts.access(auth, cid, edit, false);
        } catch (ApiException e) {
            throw new ApiException(404, "MCP_OBJECT_UNAVAILABLE", "对象不存在或无权访问");
        }
    }
}
