package com.contractreview.gateway;

import com.contractreview.common.ErrorCode;
import com.contractreview.common.Json;
import com.contractreview.common.ConflictException;
import com.contractreview.persistence.ExternalCallRepository;
import com.contractreview.persistence.KnowledgeRepository;
import com.contractreview.persistence.KnowledgeRepository.OfficialSource;
import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.SupplementRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 官方网页补查网关（阶段⑥ M5，AC-EXT-006）。
 *
 * <p>补查第三腿（本地 → 法律 MCP → 官方网页）的「直接抓取」实现：无付费搜索凭证，
 * 只访问 {@code official_source_registry} 中登记且启用的官方来源；搜索经
 * {@code search_url}（含 {@code {query}} 占位）直接 HTTP 抓取并正则提取结果链接，
 * 正文获取经 {@code fetch_official_source} 校验域名 + {@code allowed_path_pattern} 后抓正文。
 * 临时资料标 {@code unverified=true}，不自动发布。</p>
 *
 * <p>与法律 MCP 相同：未启用/不可达/超限时如实记 {@code external_call}(provider=OFFICIAL_WEB) +
 * {@code supplement_attempt}(stage=OFFICIAL_WEB)，降级返回，不阻塞本地问答。</p>
 */
@Service
public class OfficialWebGatewayService {

    private static final Logger log = LoggerFactory.getLogger(OfficialWebGatewayService.class);

    private static final String STAGE = "OFFICIAL_WEB";
    private static final String CALL_KIND = "OFFICIAL_WEB";
    private static final String PROVIDER = "OFFICIAL_WEB";

    private static final Pattern LINK_PATTERN = Pattern.compile(
            "<a[^>]+href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TAG_PATTERN = Pattern.compile("(?s)<[^>]+>");
    private static final Pattern SCRIPT_STYLE = Pattern.compile("(?s)<(script|style)[^>]*>.*?</\\1>");

    private final boolean enabled;
    private final Duration requestTimeout;
    private final int maxContentChars;
    private final String userAgent;

    private final RunRepository runRepository;
    private final ExternalCallRepository externalCallRepository;
    private final SupplementRepository supplementRepository;
    private final KnowledgeRepository knowledgeRepository;
    private final RequestFingerprint fingerprint;
    private final TransactionTemplate tx;

    private final HttpClient httpClient;
    private final JsonMapper mapper = Json.MAPPER;

    /** 一次补查调用的事务预留（external_call id + supplement_attempt id）。 */
    private record Reservation(long callId, String attemptId) {}

    public OfficialWebGatewayService(
            @Value("${app.official-web.enabled:false}") boolean enabled,
            @Value("${app.official-web.request-timeout:5s}") Duration requestTimeout,
            @Value("${app.official-web.max-content-chars:20000}") int maxContentChars,
            @Value("${app.official-web.user-agent:contract-review-demo/0.1 (+local)}") String userAgent,
            RunRepository runRepository,
            ExternalCallRepository externalCallRepository,
            SupplementRepository supplementRepository,
            KnowledgeRepository knowledgeRepository,
            RequestFingerprint fingerprint,
            PlatformTransactionManager transactionManager) {
        this.enabled = enabled;
        this.requestTimeout = requestTimeout;
        this.maxContentChars = maxContentChars;
        this.userAgent = userAgent;
        this.runRepository = runRepository;
        this.externalCallRepository = externalCallRepository;
        this.supplementRepository = supplementRepository;
        this.knowledgeRepository = knowledgeRepository;
        this.fingerprint = fingerprint;
        this.tx = new TransactionTemplate(transactionManager);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(requestTimeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /** {@code search_official_sources(query)}：直接抓取登记来源的搜索页，返回结果链接。 */
    public Map<String, Object> searchOfficialSources(String runId, Map<String, Object> arguments) {
        String query = str(arguments, "query", "");
        if (!enabled) {
            return degradedSearch("DISABLED", "OFFICIAL_WEB_DISABLED", "官方网页补查未启用");
        }
        if (query.isBlank()) {
            return degradedSearch("FAILED", ErrorCode.VALIDATION_ERROR.code(), "缺少参数 query");
        }
        List<OfficialSource> sources = knowledgeRepository.findEnabledOfficialSources().stream()
                .filter(source -> source.searchUrl() != null && !source.searchUrl().isBlank())
                .toList();
        if (sources.isEmpty()) {
            return degradedSearch("SKIPPED", "OFFICIAL_WEB_DISABLED", "未配置可搜索的官方来源");
        }

        Map<String, Object> outbound = new LinkedHashMap<>();
        outbound.put("tool", "search_official_sources");
        outbound.put("query", query);
        Reservation r;
        try {
            r = reserve(runId, "search_official_sources", outbound, true);
        } catch (ConflictException e) {
            if (e.errorCode() == ErrorCode.LIMIT_EXCEEDED) {
                return degradedSearch("SKIPPED", ErrorCode.LIMIT_EXCEEDED.code(), e.getMessage());
            }
            throw e;
        }
        try {
            List<Map<String, Object>> hits = new ArrayList<>();
            Map<String, String> sourceErrors = new LinkedHashMap<>();
            for (OfficialSource source : sources) {
                try {
                    hits.addAll(scrapeSearch(source, query));
                } catch (RuntimeException e) {
                    sourceErrors.put(source.sourceCode(), classify(e).code());
                }
            }
            if (sourceErrors.size() == sources.size()) {
                Map<String, Object> failure = settleFail(r, true, ErrorCode.OFFICIAL_WEB_UNREACHABLE,
                        "所有官方搜索来源均失败：" + sourceErrors);
                failure.put("sourceErrors", sourceErrors);
                return failure;
            }
            String attemptStatus = hits.isEmpty() ? "INSUFFICIENT" : "SUCCEEDED";
            String payload = mapper.writeValueAsString(Map.of("hits", hits, "sourceErrors", sourceErrors));
            settleOk(r, attemptStatus, payload, hits.size() + " 条命中，" + sourceErrors.size() + " 个来源失败");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("hits", hits);
            result.put("sourceErrors", sourceErrors);
            result.put("unverified", true);
            result.put("supplement", supplementMeta(attemptStatus, null, null));
            return result;
        } catch (RuntimeException e) {
            return settleFail(r, true, classify(e), e.getMessage());
        }
    }

    /** {@code fetch_official_source(url)}：校验域名/路径后抓取正文并抽取纯文本。 */
    public Map<String, Object> fetchOfficialSource(String runId, Map<String, Object> arguments) {
        String url = str(arguments, "url", "");
        if (!enabled) {
            return degradedFetch("DISABLED", "OFFICIAL_WEB_DISABLED", "官方网页补查未启用");
        }
        OfficialSource source = matchSource(url);
        if (source == null) {
            return degradedFetch("FAILED", ErrorCode.OFFICIAL_WEB_BLOCKED.code(),
                    "URL 不在登记并允许的官方来源内：" + url);
        }

        Map<String, Object> outbound = new LinkedHashMap<>();
        outbound.put("tool", "fetch_official_source");
        outbound.put("url", url);
        Reservation r;
        try {
            r = reserve(runId, "fetch_official_source", outbound, false);
        } catch (ConflictException e) {
            if (e.errorCode() == ErrorCode.LIMIT_EXCEEDED) {
                return degradedFetch("SKIPPED", ErrorCode.LIMIT_EXCEEDED.code(), e.getMessage());
            }
            throw e;
        }
        try {
            String text = toText(get(url));
            String payload = mapper.writeValueAsString(Map.of("url", url, "text", text));
            settleOk(r, "SUCCEEDED", payload, text.length() + " 字符");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("url", url);
            result.put("source", source.sourceCode());
            result.put("title", source.name());
            result.put("text", text);
            result.put("unverified", true);
            result.put("supplement", supplementMeta("SUCCEEDED", null, null));
            return result;
        } catch (RuntimeException e) {
            return settleFail(r, false, classify(e), e.getMessage());
        }
    }

    /** 抓取单个来源搜索页，正则提取 <a> 链接（标题 + 绝对 URL，仅登记域名）。 */
    private List<Map<String, Object>> scrapeSearch(OfficialSource source, String query) {
        List<Map<String, Object>> hits = new ArrayList<>();
        String url = source.searchUrl().replace("{query}", encode(query));
        String html = get(url);
        Matcher m = LINK_PATTERN.matcher(html);
        int limit = 10;
        while (m.find() && hits.size() < limit) {
            String href = m.group(1).trim();
            String title = toText(m.group(2)).trim();
            // 过滤 JS 渲染模板占位（如 {{ source }}、/url）与无效链接
            if (href.startsWith("javascript") || href.startsWith("#") || title.isEmpty()
                    || href.contains("{{") || title.contains("{{") || href.endsWith("/url")) {
                continue;
            }
            String abs = absolutize(source.baseUrl(), href);
            if (!sameHost(abs, source.domain())) {
                continue;
            }
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("source", source.sourceCode());
            h.put("url", abs);
            h.put("title", title);
            hits.add(h);
        }
        return hits;
    }

    /** 校验 URL 属于某个登记来源（域名一致 + allowed_path_pattern 匹配）。 */
    private OfficialSource matchSource(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                || host == null) {
            return null;
        }
        for (OfficialSource source : knowledgeRepository.findEnabledOfficialSources()) {
            if (!source.domain().equalsIgnoreCase(host)) {
                continue;
            }
            if (source.allowedPathPattern() != null && !source.allowedPathPattern().isBlank()
                    && !uri.getPath().matches(source.allowedPathPattern())) {
                continue;
            }
            return source;
        }
        return null;
    }

    private String get(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(requestTimeout)
                    .header("User-Agent", userAgent)
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                ErrorCode code = (resp.statusCode() == 401 || resp.statusCode() == 403
                        || resp.statusCode() == 429)
                        ? ErrorCode.OFFICIAL_WEB_BLOCKED : ErrorCode.OFFICIAL_WEB_UNREACHABLE;
                throw new ConflictException(code, "HTTP " + resp.statusCode());
            }
            return resp.body();
        } catch (java.net.http.HttpTimeoutException e) {
            throw new ConflictException(ErrorCode.OFFICIAL_WEB_TIMEOUT, "超时：" + url);
        } catch (IOException e) {
            throw new ConflictException(ErrorCode.OFFICIAL_WEB_UNREACHABLE, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConflictException(ErrorCode.OFFICIAL_WEB_UNREACHABLE, "线程中断");
        }
    }

    /** HTML → 纯文本（去 script/style/标签 + 实体基本转义 + 空白归一 + 截断）。 */
    private String toText(String html) {
        if (html == null) {
            return "";
        }
        String s = SCRIPT_STYLE.matcher(html).replaceAll(" ");
        s = TAG_PATTERN.matcher(s).replaceAll(" ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > maxContentChars ? s.substring(0, maxContentChars) : s;
    }

    /** 计数预算 + attempt STARTED + external_call RESERVED→SENDING（事务）。 */
    private Reservation reserve(String runId, String tool, Map<String, Object> outbound,
            boolean isSearch) {
        String sha = fingerprint.fingerprint(outbound);
        String summary = fingerprint.canonicalize(outbound);
        String attemptId = UUID.randomUUID().toString();
        return tx.execute(status -> {
            boolean counted = isSearch
                    ? runRepository.tryIncrementWebSearch(runId)
                    : runRepository.tryIncrementWebFetch(runId);
            if (!counted) {
                throw new ConflictException(ErrorCode.LIMIT_EXCEEDED,
                        isSearch ? "补查搜索次数已达上限" : "补查获取次数已达上限");
            }
            int attemptNo = supplementRepository.nextAttemptNo(runId, STAGE);
            supplementRepository.insertStarted(attemptId, runId, STAGE, attemptNo,
                    isSearch ? 1 : 0, isSearch ? 0 : 1);
            int stepNo = externalCallRepository.nextStepNo(runId);
            long callId = externalCallRepository.insertReserved(runId, stepNo, CALL_KIND, PROVIDER,
                    tool, attemptId, sha, summary);
            externalCallRepository.markSending(callId);
            return new Reservation(callId, attemptId);
        });
    }

    /** HTTP 有响应：external_call DONE，补查状态按有无命中结算。 */
    private void settleOk(Reservation r, String attemptStatus, String payload, String summary) {
        tx.executeWithoutResult(status -> {
            externalCallRepository.markDone(r.callId(), payload, fingerprint.sha256Hex(payload), null,
                    null, 0L, "CNY", true, null, null);
            supplementRepository.finish(r.attemptId(), attemptStatus, summary, null);
        });
    }

    /** 失败结算：external_call FAILED + supplement FAILED（同事务原子提交），并降级返回。 */
    private Map<String, Object> settleFail(Reservation r, boolean isSearch,
            ErrorCode code, String message) {
        String shortMsg = abbreviate(message);
        tx.executeWithoutResult(status -> {
            externalCallRepository.markFailed(r.callId(), code.code(), shortMsg);
            supplementRepository.finish(r.attemptId(), "FAILED", null, code.code() + ": " + shortMsg);
        });
        return isSearch ? degradedSearch("FAILED", code.code(), message)
                : degradedFetch("FAILED", code.code(), message);
    }

    private ErrorCode classify(RuntimeException e) {
        if (e instanceof ConflictException ce && ce.errorCode() != null) {
            return ce.errorCode();
        }
        return ErrorCode.OFFICIAL_WEB_UNREACHABLE;
    }

    private static Map<String, Object> degradedSearch(String status, String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hits", List.of());
        m.put("unverified", true);
        m.put("supplement", supplementMeta(status, code, message));
        return m;
    }

    private static Map<String, Object> degradedFetch(String status, String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unverified", true);
        m.put("supplement", supplementMeta(status, code, message));
        return m;
    }

    private static Map<String, Object> supplementMeta(String status, String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", status);
        m.put("code", code);
        m.put("message", message);
        return m;
    }

    private static String str(Map<String, Object> args, String key, String def) {
        Object v = args == null ? null : args.get(key);
        return v == null ? def : v.toString();
    }

    private static String encode(String q) {
        return URLEncoder.encode(q, StandardCharsets.UTF_8);
    }

    private static String absolutize(String baseUrl, String href) {
        if (href.startsWith("http://") || href.startsWith("https://")) {
            return href;
        }
        if (href.startsWith("//")) {
            return "https:" + href;
        }
        return baseUrl.endsWith("/") ? baseUrl + href.replaceFirst("^/", "") : baseUrl + href;
    }

    private static boolean sameHost(String url, String domain) {
        try {
            return domain.equalsIgnoreCase(URI.create(url).getHost());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String abbreviate(String s) {
        return s == null ? "" : (s.length() > 300 ? s.substring(0, 300) : s);
    }
}
