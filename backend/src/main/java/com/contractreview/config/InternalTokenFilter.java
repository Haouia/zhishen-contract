package com.contractreview.config;

import com.contractreview.common.ApiError;
import com.contractreview.common.Json;
import com.contractreview.common.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 内部网关鉴权过滤器（S1）。
 *
 * <p>仅拦截 {@code /internal/gateway/*}（Python → Java 反向调用）。调用方必须在
 * {@code Authorization: Bearer <INTERNAL_TOKEN>} 中携带与 {@code python-service.internal-token}
 * 一致的令牌；缺失或不匹配时直接返回 401 + 统一 {@link ApiError}，不进入 Controller。</p>
 *
 * <p>为什么用 Filter 而非 Spring Security：内部网关只需要一个共享令牌，引入 security starter
 * 会带来不必要的认证链与配置面；Filter 在 DispatcherServlet 之前拦截，且可通过
 * {@code FilterRegistrationBean} 精确限定 URL 模式，业务 API 与 {@code /actuator/health}
 * 不受影响。</p>
 *
 * <p>比较使用 {@link MessageDigest#isEqual} 常量时间实现，避免逐字节短路带来的时序侧信道。</p>
 */
public class InternalTokenFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(InternalTokenFilter.class);

    private static final String BEARER_PREFIX = "Bearer ";

    private final byte[] expectedToken;
    private final JsonMapper mapper = Json.MAPPER;

    public InternalTokenFilter(String expectedToken) {
        this.expectedToken = expectedToken == null || expectedToken.isBlank()
                ? null
                : expectedToken.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        // 未配置令牌时一律拒绝：启动守卫已在非 dev/local/test 环境阻断启动，
        // 此处拒绝可防止 dev 环境误清空 INTERNAL_TOKEN 后内部网关裸奔。
        boolean allowed = expectedToken != null && matches(request);
        if (!allowed) {
            log.warn("内部网关鉴权失败：{} {}（来源 {}）", request.getMethod(), request.getRequestURI(),
                    request.getRemoteAddr());
            writeUnauthorized(response);
            return;
        }
        filterChain.doFilter(request, response);
    }

    private boolean matches(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return false;
        }
        String presented = header.substring(BEARER_PREFIX.length()).trim();
        return MessageDigest.isEqual(expectedToken, presented.getBytes(StandardCharsets.UTF_8));
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(mapper.writeValueAsString(ApiError.of(ErrorCode.UNAUTHORIZED)));
    }
}
