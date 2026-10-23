package cn.zhishen.contracts.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import java.util.*;
import cn.zhishen.contracts.ApiException;
import cn.zhishen.contracts.ContractService;
import cn.zhishen.contracts.Db;
import cn.zhishen.contracts.ReviewService;
import cn.zhishen.contracts.PilotSettings;
import static cn.zhishen.contracts.Values.*;

/**
 * M1 首批 6 只读工具的后端实现。全部只读：不触发模型、Search 或 Fetch；
 * 权限 = 授权（工具能力 ∩ 数据范围）∩ 用户当前访问权限，由服务端强制执行。
 */
@Service
public class McpTools {
    private static final List<String> CATEGORIES = List.of("网站开发", "设计服务", "技术服务", "其他", "货物采购", "住宅租赁", "劳动合同");
    private static final List<String> STATUSES = List.of("draft", "reviewed", "in_review", "approved", "changes_requested", "archived");
    private static final List<String> TASK_STATUSES = List.of("pending", "approved", "changes_requested", "cancelled");
    private final Db db;
    private final McpAuthorizationService authorizations;
    private final ReviewService review;
    private final PilotSettings pilot;
    private final ObjectMapper mapper;
    private volatile Boolean legalReady;
    public McpTools(Db db, McpAuthorizationService authorizations, ReviewService review, ObjectMapper mapper, PilotSettings pilot) {
        this.db = db;
        this.authorizations = authorizations;
        this.review = review;
        this.mapper = mapper;
        this.pilot = pilot;
    }
    // ---------- search_contracts ----------
    public Map<String, Object> searchContracts(Map<String, Object> auth, Map<String, Object> d) {
        authorizations.requireTool(auth, "search_contracts");
        long uid = num(auth.get("id"));
        boolean admin = "admin".equals(auth.get("role"));
        int page = integer(d, "page", 1, 1, 10000);
        int size = integer(d, "page_size", 20, 1, 50);
        List<Object> args = new ArrayList<>();
        String where = admin ? ContractService.activeScope() : ContractService.readScope();
        if (!admin) args.addAll(List.of(uid, uid, uid));
        if (pilot != null && pilot.enabled()) { where += " AND c.client_id=?"; args.add(pilot.configuredClientId()); }
        where += authorizations.rangeWhere(auth, args, "c");
        String query = text(d, "query", 80, false);
        if (!query.isEmpty()) {
            String pattern = "%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            where += " AND (c.title LIKE ? ESCAPE '!' OR c.counterparty LIKE ? ESCAPE '!' OR p.name LIKE ? ESCAPE '!')";
            args.addAll(List.of(pattern, pattern, pattern));
        }
        String category = text(d, "category", 24, false);
        if (!category.isEmpty()) { choice(d, "category", CATEGORIES.toArray(String[]::new)); where += " AND c.category=?"; args.add(category); }
        String status = text(d, "status", 24, false);
        if (!status.isEmpty()) { choice(d, "status", STATUSES.toArray(String[]::new)); where += " AND c.status=?"; args.add(status); }
        if (d.get("project_id") != null) {
            where += " AND c.project_id=?"; args.add(id(d.get("project_id")));
        }
        String sort = text(d, "sort", 20, false), direction = text(d, "direction", 4, false);
        String column = switch (sort) {
            case "", "updated" -> "c.updated_at";
            case "created" -> "c.created_at";
            case "title" -> "c.title";
            default -> throw new ApiException(400, "排序字段不支持");
        };
        if (direction.isEmpty()) direction = "desc";
        if (!Set.of("asc", "desc").contains(direction)) throw new ApiException(400, "排序方向无效");
        long total = db.count("SELECT COUNT(*) FROM contracts c LEFT JOIN projects p ON p.id=c.project_id WHERE " + where, args.toArray());
        int pages = (int) Math.max(1, (total + size - 1) / size);
        page = Math.min(page, pages);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) (page - 1) * size);
        var rows = db.all("SELECT c.id contract_id,c.title,c.counterparty,c.category,c.status,c.project_id,c.updated_at,p.name project_name,"
                + "(SELECT COUNT(*) FROM versions WHERE contract_id=c.id) version_count,"
                + "(SELECT MAX(number) FROM versions WHERE contract_id=c.id) latest_version_no "
                + "FROM contracts c LEFT JOIN projects p ON p.id=c.project_id WHERE " + where
                + " ORDER BY " + column + " " + direction + ",c.id " + direction + " LIMIT ? OFFSET ?", pageArgs.toArray());
        String text = "授权范围内共 " + total + " 份合同，当前第 " + page + "/" + pages + " 页，返回 " + rows.size() + " 条元数据。";
        return Map.of("items", rows, "total", total, "page", page, "page_size", size, "pages", pages, "text", text);
    }
    // ---------- read_contract_version ----------
    public Map<String, Object> readContractVersion(Map<String, Object> auth, Map<String, Object> d) {
        authorizations.requireTool(auth, "read_contract_version");
        authorizations.requireBody(auth);
        long cid = id(d.get("contract_id"));
        var c = authorizations.access(auth, cid, false);
        authorizations.requireScope(auth, cid, c.get("project_id"));
        var v = findVersion(cid, versionRef(d, ""));
        if (v == null) throw new ApiException(404, "MCP_OBJECT_UNAVAILABLE", "对象不存在或无权访问");
        int offset = integer(d, "offset_paragraph", 1, 1, 1_000_000);
        int limit = integer(d, "limit", 20, 1, 20);
        String[] all = ((String) v.get("content")).split("\n");
        int total = all.length;
        int start = Math.min(offset - 1, total);
        List<Map<String, Object>> paragraphs = new ArrayList<>();
        for (int k = start; k < Math.min(total, start + limit); k++)
            paragraphs.add(Map.of("paragraph_no", k + 1, "text", all[k]));
        boolean hasMore = start + limit < total;
        String text = "合同 " + c.get("title") + " 版本 V" + v.get("number") + "，共 " + total + " 段，返回第 "
                + (paragraphs.isEmpty() ? 0 : num(paragraphs.getFirst().get("paragraph_no"))) + "–"
                + (paragraphs.isEmpty() ? 0 : num(paragraphs.getLast().get("paragraph_no"))) + " 段" + (hasMore ? "（还有更多段落）" : "") + "。";
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contract_id", cid);
        result.put("contract_title", c.get("title"));
        result.put("version_id", num(v.get("id")));
        result.put("version_no", num(v.get("number")));
        result.put("note", String.valueOf(v.get("note")));
        result.put("created_at", String.valueOf(v.get("created_at")));
        result.put("total_paragraphs", total);
        result.put("offset_paragraph", start + 1);
        result.put("limit", limit);
        result.put("has_more", hasMore);
        result.put("paragraphs", paragraphs);
        result.put("source", Map.of("kind", "contract_version", "contract_id", cid, "version_id", num(v.get("id"))));
        result.put("text", text);
        return result;
    }
    // ---------- get_review_result ----------
    public Map<String, Object> locateReport(Map<String, Object> auth, Map<String, Object> d) {
        authorizations.requireTool(auth, "get_review_result");
        authorizations.requireReports(auth);
        Map<String, Object> report;
        long cid;
        if (d.get("report_id") != null) {
            long rid = id(d.get("report_id"));
            report = db.one("SELECT r.*,v.number version_no FROM reports r JOIN versions v ON v.id=r.version_id WHERE r.id=?", rid);
            if (report == null) throw new ApiException(404, "MCP_OBJECT_UNAVAILABLE", "对象不存在或无权访问");
            cid = num(report.get("contract_id"));
        } else {
            cid = id(d.get("contract_id"));
            Long vid = optionalId(d, "version_id");
            report = vid != null
                    ? db.one("SELECT r.*,v.number version_no FROM reports r JOIN versions v ON v.id=r.version_id WHERE r.contract_id=? AND r.version_id=?", cid, vid)
                    : db.one("SELECT r.*,v.number version_no FROM reports r JOIN versions v ON v.id=r.version_id WHERE r.contract_id=? ORDER BY v.number DESC LIMIT 1", cid);
            if (report == null) throw new ApiException(404, "MCP_OBJECT_UNAVAILABLE", "对象不存在或无权访问");
        }
        var c = authorizations.access(auth, cid, false);
        authorizations.requireScope(auth, cid, c.get("project_id"));
        JsonNode output = review.parse((String) report.get("output"));
        List<Map<String, Object>> checks = new ArrayList<>();
        for (JsonNode check : output.path("checks")) {
            Map<String, Object> item = mapper.convertValue(check, new TypeReference<Map<String, Object>>() {});
            item.put("rule_name", review.ruleNames.getOrDefault(String.valueOf(item.get("rule_code")), String.valueOf(item.get("rule_code"))));
            checks.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : List.of("id", "version_id", "version_no", "mode", "provider", "model_name", "prompt_version", "policy_version",
                "sample_id", "validation_status", "input_hash", "approval_reference", "approval_sha256", "created_at"))
            out.put(key, report.get(key));
        out.put("report_id", report.get("id"));
        out.put("contract_id", cid);
        out.put("contract_title", c.get("title"));
        out.put("checks", checks);
        out.put("source", Map.of("kind", "review_report", "mode", String.valueOf(report.get("mode")),
                "provider", String.valueOf(report.get("provider")), "policy_version", String.valueOf(report.get("policy_version")),
                "prompt_version", String.valueOf(report.get("prompt_version"))));
        String origin = "mock".equals(String.valueOf(report.get("mode"))) ? "固定结果" : "AI 生成";
        String text = "合同《" + c.get("title") + "》V" + report.get("version_no") + " 的审查报告（来源：" + origin
                + " · 供应商 " + report.get("provider") + " · 规则版本 " + report.get("policy_version") + "），共 " + checks.size() + " 项检查。";
        out.put("text", text);
        return out;
    }
    // ---------- list_review_tasks ----------
    public Map<String, Object> listTasks(Map<String, Object> auth, Map<String, Object> d) {
        authorizations.requireTool(auth, "list_review_tasks");
        long uid = num(auth.get("id"));
        boolean admin = "admin".equals(auth.get("role"));
        int page = integer(d, "page", 1, 1, 10000);
        int size = integer(d, "page_size", 20, 1, 50);
        List<Object> args = new ArrayList<>();
        String where = admin ? ContractService.activeScope() : ContractService.readScope();
        if (!admin) args.addAll(List.of(uid, uid, uid));
        if (pilot != null && pilot.enabled()) { where += " AND c.client_id=?"; args.add(pilot.configuredClientId()); }
        where += authorizations.rangeWhere(auth, args, "c");
        if (d.get("contract_id") != null) {
            long cid = id(d.get("contract_id"));
            var c = authorizations.access(auth, cid, false);
            authorizations.requireScope(auth, cid, c.get("project_id"));
            where += " AND c.id=?";
            args.add(cid);
        }
        String status = text(d, "status", 24, false);
        if (!status.isEmpty()) { choice(d, "status", TASK_STATUSES.toArray(String[]::new)); where += " AND t.status=?"; args.add(status); }
        long total = db.count("SELECT COUNT(*) FROM tasks t JOIN contracts c ON c.id=t.contract_id WHERE " + where, args.toArray());
        int pages = (int) Math.max(1, (total + size - 1) / size);
        page = Math.min(page, pages);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) (page - 1) * size);
        var rows = db.all("SELECT t.id task_id,t.contract_id,t.version_id,v.number version_no,t.title,t.status,t.decision,t.due_date,"
                + "t.created_at,t.completed_at,t.assignee_id,u.name assignee_name,t.creator_id,cu.name creator_name,c.title contract_title "
                + "FROM tasks t JOIN contracts c ON c.id=t.contract_id JOIN users u ON u.id=t.assignee_id JOIN users cu ON cu.id=t.creator_id "
                + "JOIN versions v ON v.id=t.version_id WHERE " + where + " ORDER BY t.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        String text = "授权范围内共 " + total + " 项复核任务（当前访问权限实时检查），第 " + page + "/" + pages + " 页。";
        return Map.of("items", rows, "total", total, "page", page, "page_size", size, "pages", pages, "text", text);
    }
    // ---------- compare_versions ----------
    public Map<String, Object> compareVersions(Map<String, Object> auth, Map<String, Object> d) {
        authorizations.requireTool(auth, "compare_versions");
        authorizations.requireBody(auth);
        long cid = id(d.get("contract_id"));
        var c = authorizations.access(auth, cid, false);
        authorizations.requireScope(auth, cid, c.get("project_id"));
        var base = versionRef(d, "base");
        var target = versionRef(d, "target");
        var bv = findVersion(cid, base);
        var tv = findVersion(cid, target);
        if (bv == null || tv == null) throw new ApiException(404, "MCP_OBJECT_UNAVAILABLE", "对象不存在或无权访问");
        if (num(bv.get("id")) == num(tv.get("id"))) throw new ApiException(400, "请选择两个不同的版本");
        List<String> a = List.of(((String) bv.get("content")).split("\n"));
        List<String> b = List.of(((String) tv.get("content")).split("\n"));
        var result = ParagraphDiff.compare(a, b);
        String text = "V" + bv.get("number") + " → V" + tv.get("number") + "：不变 " + result.unchanged() + " 段、删除 " + result.removed()
                + " 段、新增 " + result.added() + " 段。按段落内容匹配，非文字级修订，不判断法律含义。";
        return Map.of("contract_id", cid, "contract_title", c.get("title"),
                "base", Map.of("version_id", num(bv.get("id")), "version_no", num(bv.get("number"))),
                "target", Map.of("version_id", num(tv.get("id")), "version_no", num(tv.get("number"))),
                "summary", Map.of("unchanged", result.unchanged(), "removed", result.removed(), "added", result.added()),
                "rows", result.rows(), "algorithm", "paragraph_lcs",
                "notice", "按段落内容匹配，显示新增与删除；不是文字级修订，也不判断法律含义。", "text", text);
    }
    // ---------- read_legal_source ----------
    public Map<String, Object> readLegalSource(Map<String, Object> auth, Map<String, Object> d) {
        authorizations.requireTool(auth, "read_legal_source");
        if (!legalAvailable()) throw new ApiException(503, "MCP_LEGAL_UNAVAILABLE", "法规快照尚未就绪，请稍后再试");
        long sid = id(d.get("source_id"));
        var doc = db.one("SELECT * FROM legal_sources WHERE id=?", sid);
        if (doc == null) throw new ApiException(404, "MCP_OBJECT_UNAVAILABLE", "对象不存在或无权访问");
        int offset = integer(d, "offset", 1, 1, 1_000_000);
        int limit = integer(d, "limit", 20, 1, 50);
        String articleNo = text(d, "article_no", 32, false);
        List<Object> args = new ArrayList<>();
        args.add(sid);
        String where = "source_id=?";
        if (!articleNo.isEmpty()) { where += " AND article_no=?"; args.add(articleNo); }
        long total = db.count("SELECT COUNT(*) FROM legal_articles WHERE " + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(limit);
        pageArgs.add((long) (offset - 1));
        var articleRows = db.all("SELECT article_no,content,verified FROM legal_articles WHERE " + where + " ORDER BY article_no LIMIT ? OFFSET ?", pageArgs.toArray());
        List<Map<String, Object>> articles = new ArrayList<>();
        for (var row : articleRows) {
            Object content = row.get("content");
            articles.add(Map.of("article_no", String.valueOf(row.get("article_no")),
                    "content", content == null ? "" : content, "verified", num(row.get("verified")) == 1,
                    "pending_verification", content == null || num(row.get("verified")) != 1));
        }
        Map<String, Object> document = new LinkedHashMap<>();
        for (String key : List.of("id", "name", "issuing_authority", "document_no", "publish_date", "effective_date",
                "effectiveness_status", "source_url", "fetched_at", "snapshot_no", "summary", "digest"))
            document.put(key, doc.get(key));
        String text = "《" + doc.get("name") + "》（" + doc.get("issuing_authority") + "）快照第 " + doc.get("snapshot_no") + " 版，"
                + "共 " + total + " 条条文记录，返回 " + articles.size() + " 条。快照时间为抓取时间，不代表已核验当前规定；待核实条目已标注。";
        return Map.of("document", document, "articles", articles, "total_articles", total, "offset", offset, "limit", limit,
                "notice", "快照时间为抓取时间，不代表已核验当前规定；待核实条目已标注，搜索摘要不能充当法条原文。", "text", text);
    }
    // ---------- 内部助手 ----------
    private boolean legalAvailable() {
        if (legalReady == null) {
            synchronized (this) {
                if (legalReady == null)
                    legalReady = db.count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('legal_sources','legal_articles')") == 2;
            }
        }
        return legalReady;
    }
    private Map<String, Object> findVersion(long cid, Map<String, Object> ref) {
        Object idValue = ref.get("version_id");
        Object noValue = ref.get("version_no");
        if (idValue != null && noValue == null)
            return db.one("SELECT * FROM versions WHERE id=? AND contract_id=?", id(idValue), cid);
        if (noValue != null && idValue == null) {
            Object n = noValue;
            if (!(n instanceof Byte || n instanceof Short || n instanceof Integer || n instanceof Long) || num(n) < 1 || num(n) > 50)
                throw new ApiException(400, "版本号无效");
            return db.one("SELECT * FROM versions WHERE contract_id=? AND number=?", cid, num(n));
        }
        throw new ApiException(400, "请提供 version_id 或 version_no（二选一）");
    }
    /** 提取 base/target 参数（{version_id}|{version_no} 键带前缀），返回 ref Map。 */
    private Map<String, Object> versionRef(Map<String, Object> d, String prefix) {
        Map<String, Object> ref = new HashMap<>();
        for (String key : List.of("version_id", "version_no"))
            if (d.get(prefix.isEmpty() ? key : prefix + "_" + key) != null)
                ref.put(key, d.get(prefix.isEmpty() ? key : prefix + "_" + key));
        if (ref.isEmpty()) throw new ApiException(400, "请提供 " + (prefix.isEmpty() ? "" : prefix + "_") + "version_id 或 " + (prefix.isEmpty() ? "" : prefix + "_") + "version_no");
        if (ref.size() == 2) throw new ApiException(400, "version_id 与 version_no 二选一");
        return ref;
    }
    private int integer(Map<String, Object> d, String key, int fallback, int min, int max) {
        Object v = d.get(key);
        if (v == null) return fallback;
        long n;
        if (v instanceof Byte || v instanceof Short || v instanceof Integer || v instanceof Long) n = ((Number) v).longValue();
        else {
            try {
                String s = String.valueOf(v).strip();
                if (!s.matches("[0-9]{1,9}")) throw new IllegalArgumentException();
                n = Long.parseLong(s);
            } catch (Exception e) { throw new ApiException(400, key + " 超出范围"); }
        }
        if (n < min || n > max) throw new ApiException(400, key + " 超出范围");
        return (int) n;
    }
    private Long optionalId(Map<String, Object> d, String key) {
        Object v = d.get(key);
        return v == null ? null : id(v);
    }
}
