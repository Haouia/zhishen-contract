package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.net.URI;
import java.util.*;

@Component
@Order(1)
public class LocalSecurityFilter extends OncePerRequestFilter {
    private final ObjectMapper mapper;
    private final String publicOrigin,publicHost;
    public LocalSecurityFilter(ObjectMapper mapper,@Value("${app.public-origin:}") String origin,
                               @Value("${app.session.secure:false}") boolean secure,
                               @Value("${app.pilot.enabled:false}") boolean pilot) {
        this.mapper=mapper;
        if(origin==null||origin.isBlank()) {publicOrigin=null;publicHost=null;return;}
        URI uri;
        try {uri=URI.create(origin);}catch(IllegalArgumentException e){throw new IllegalArgumentException("APP_PUBLIC_ORIGIN must be an HTTPS origin",e);}
        if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getRawUserInfo()!=null
                ||(uri.getRawPath()!=null&&!uri.getRawPath().isEmpty())||uri.getRawQuery()!=null
                ||uri.getRawFragment()!=null||uri.getPort()==0||!secure||!pilot)
            throw new IllegalArgumentException("APP_PUBLIC_ORIGIN requires an HTTPS origin, pilot mode and SESSION_SECURE=true");
        publicOrigin=uri.toString();publicHost=uri.getRawAuthority();
    }
    @Override
    protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain) throws ServletException,IOException {
        res.setHeader("Cache-Control","no-store");res.setHeader("X-Content-Type-Options","nosniff");res.setHeader("X-Frame-Options","DENY");res.setHeader("Referrer-Policy","same-origin");
        res.setHeader("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
        try {
            Set<String> hosts=Set.of("127.0.0.1:"+req.getLocalPort(),"localhost:"+req.getLocalPort());
            String host=req.getHeader("Host");
            if(publicOrigin==null) {
                if(!hosts.contains(host))throw new ApiException(403,"HOST_REJECTED","仅允许本机访问");
            } else {
                if(!publicHost.equalsIgnoreCase(host)||!Set.of("127.0.0.1","0:0:0:0:0:0:0:1","::1").contains(req.getRemoteAddr())
                        ||!"https".equals(req.getHeader("X-Forwarded-Proto"))||req.getHeader("Forwarded")!=null
                        ||(req.getHeader("X-Forwarded-Host")!=null&&!publicHost.equalsIgnoreCase(req.getHeader("X-Forwarded-Host"))))
                    throw new ApiException(403,"PROXY_REJECTED","仅允许受信任的 HTTPS 代理访问");
                res.setHeader("Strict-Transport-Security","max-age=31536000");
            }
            String path=req.getRequestURI();
            if(path.startsWith("/api/")) {
                String origin=req.getHeader("Origin");
                if(publicOrigin==null) {
                    if(origin!=null&&!hosts.stream().anyMatch(h->origin.equals("http://"+h)))throw new ApiException(403,"ORIGIN_REJECTED","不允许跨站请求");
                } else if((origin!=null&&!publicOrigin.equals(origin))
                        ||(!Set.of("GET","HEAD","OPTIONS").contains(req.getMethod())&&origin==null))
                    throw new ApiException(403,"ORIGIN_REJECTED","不允许跨站请求");
                long limit=path.startsWith("/api/docx/")?3145728:65536;
                if(req.getContentLengthLong()>limit)throw new ApiException(413,"请求过大");
                if(req.getHeader("Transfer-Encoding")!=null)throw new ApiException(400,"不支持分块请求");
            } else if(!Set.of("/","/index.html","/app.js","/assistant.js","/style.css","/assistant-ui.css","/assets/terra-background.png","/favicon.svg",
                    "/qa.html","/qa.js","/qa.css","/drafting.html","/drafting.js","/drafting.css","/analysis.html","/analysis.js","/analysis.css",
                    "/mcp-admin.html","/mcp-admin.js","/mcp-admin.css","/mcp-proposals.html","/mcp-proposals.js","/mcp-proposals.css").contains(path))throw new ApiException(404,"NOT_FOUND","页面不存在");
            chain.doFilter(req,res);
        } catch(ApiException e) {res.setStatus(e.status);res.setContentType("application/json;charset=UTF-8");mapper.writeValue(res.getOutputStream(),Map.of("error",Map.of("code",e.code,"message",e.getMessage())));}
    }
}
