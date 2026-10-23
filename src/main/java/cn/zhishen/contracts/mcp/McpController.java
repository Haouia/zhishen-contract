package cn.zhishen.contracts.mcp;

import cn.zhishen.contracts.ApiException;
import cn.zhishen.contracts.AuthService;
import cn.zhishen.contracts.Db;
import cn.zhishen.contracts.Values;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import java.util.function.Function;

@RestController
public class McpController {
    private final AuthService webAuth;
    private final McpAuthorizationService authorizations;
    private final McpSettingsService settings;
    private final McpTools tools;
    private final Db db;
    private final ObjectMapper mapper;

    public McpController(AuthService webAuth, McpAuthorizationService authorizations, McpSettingsService settings,
                         McpTools tools, Db db, ObjectMapper mapper) {
        this.webAuth = webAuth;
        this.authorizations = authorizations;
        this.settings = settings;
        this.tools = tools;
        this.db = db;
        this.mapper = mapper;
    }

    @GetMapping("/api/mcp/authorizations")
    public Map<String, Object> listAuthorizations(HttpServletRequest request) {
        settings.requireM1();
        return authorizations.list(webAuth.authorize(session(request), null, false));
    }

    @PostMapping("/api/mcp/authorizations")
    public Map<String, Object> createAuthorization(HttpServletRequest request,
                                                    @RequestBody Map<String, Object> data) {
        settings.requireM1();
        String token = session(request);
        return authorizations.create(webAuth.authorize(token, request.getHeader("X-CSRF-Token"), true), token, data);
    }

    @DeleteMapping("/api/mcp/authorizations/{id}")
    public Map<String, Object> revokeAuthorization(HttpServletRequest request, @PathVariable long id) {
        settings.requireM1();
        return authorizations.revoke(webAuth.authorize(session(request), request.getHeader("X-CSRF-Token"), true), id);
    }

    @PostMapping("/api/integrations/mcp/search/contracts")
    public Map<String, Object> search(HttpServletRequest request, @RequestBody(required = false) Map<String, Object> data) {
        Map<String, Object> input = body(data);
        return call(request, "search_contracts", input, auth -> tools.searchContracts(auth, input));
    }

    @PostMapping("/api/integrations/mcp/contracts/{contractId}/versions/{versionId}/paragraphs")
    public Map<String, Object> readVersion(HttpServletRequest request, @PathVariable long contractId, @PathVariable long versionId,
                                           @RequestBody(required = false) Map<String, Object> data) {
        Map<String, Object> input = body(data);
        input.put("contract_id", contractId);
        input.put("version_id", versionId);
        return call(request, "read_contract_version", input, auth -> tools.readContractVersion(auth, input));
    }

    @PostMapping("/api/integrations/mcp/contracts/{contractId}/versions/paragraphs")
    public Map<String, Object> readVersionNumber(HttpServletRequest request, @PathVariable long contractId,
                                                  @RequestBody Map<String, Object> data) {
        Map<String, Object> input = body(data);
        input.put("contract_id", contractId);
        return call(request, "read_contract_version", input, auth -> tools.readContractVersion(auth, input));
    }

    @PostMapping("/api/integrations/mcp/reports/locate")
    public Map<String, Object> report(HttpServletRequest request, @RequestBody Map<String, Object> data) {
        return call(request, "get_review_result", data, auth -> tools.locateReport(auth, data));
    }

    @PostMapping("/api/integrations/mcp/tasks")
    public Map<String, Object> tasks(HttpServletRequest request, @RequestBody(required = false) Map<String, Object> data) {
        Map<String, Object> input = body(data);
        return call(request, "list_review_tasks", input, auth -> tools.listTasks(auth, input));
    }

    @PostMapping("/api/integrations/mcp/contracts/{contractId}/compare")
    public Map<String, Object> compare(HttpServletRequest request, @PathVariable long contractId,
                                       @RequestBody Map<String, Object> data) {
        Map<String, Object> input = body(data);
        input.put("contract_id", contractId);
        return call(request, "compare_versions", input, auth -> tools.compareVersions(auth, input));
    }

    @PostMapping("/api/integrations/mcp/legal-sources/locate")
    public Map<String, Object> legal(HttpServletRequest request, @RequestBody Map<String, Object> data) {
        return call(request, "read_legal_source", data, auth -> tools.readLegalSource(auth, data));
    }

    private Map<String, Object> call(HttpServletRequest request, String tool, Map<String, Object> input,
                                     Function<Map<String, Object>, Map<String, Object>> action) {
        settings.requireM1();
        Map<String, Object> auth = authorizations.authorize(request.getHeader("Authorization"));
        long authorizationId = Values.num(auth.get("authorization_id"));
        String target = target(input);
        String requestHash = Values.sha(mapper.valueToTree(input).toString());
        try {
            Map<String, Object> result = action.apply(auth);
            audit(authorizationId, tool, target, "SUCCEEDED", null, requestHash);
            return result;
        } catch (ApiException e) {
            String status = e.status() == 400 ? "INVALID" : e.status() == 404 || e.status() == 503 ? "UNAVAILABLE" : "DENIED";
            audit(authorizationId, tool, target, status, e.code(), requestHash);
            throw e;
        }
    }

    private void audit(long authorizationId, String tool, String target, String status, String code, String requestHash) {
        db.update("INSERT INTO mcp_audit(authorization_id,tool_name,target_ref,status,error_code,request_hash,created_at) VALUES(?,?,?,?,?,?,?)",
                authorizationId, tool, target, status, code, requestHash, Db.now());
    }

    private static Map<String, Object> body(Map<String, Object> data) {
        return data == null ? new LinkedHashMap<>() : new LinkedHashMap<>(data);
    }

    private static String session(HttpServletRequest request) {
        if (request.getCookies() != null)
            for (Cookie cookie : request.getCookies())
                if ("session".equals(cookie.getName())) return cookie.getValue();
        return "";
    }

    private static String target(Map<String, Object> data) {
        List<String> refs = new ArrayList<>();
        for (String key : List.of("contract_id", "version_id", "report_id", "source_id"))
            if (data.get(key) instanceof Number n && n.longValue() > 0) refs.add(key + ":" + n.longValue());
        return String.join(",", refs);
    }
}
