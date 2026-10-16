package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.*;

@Component
@Order(1)
public class LocalSecurityFilter extends OncePerRequestFilter {
    private final ObjectMapper mapper;
    public LocalSecurityFilter(ObjectMapper mapper){this.mapper=mapper;}
    @Override
    protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain) throws ServletException,IOException {
        res.setHeader("Cache-Control","no-store");res.setHeader("X-Content-Type-Options","nosniff");res.setHeader("X-Frame-Options","DENY");res.setHeader("Referrer-Policy","same-origin");
        res.setHeader("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
        try {
            Set<String> hosts=Set.of("127.0.0.1:"+req.getLocalPort(),"localhost:"+req.getLocalPort());
            if(!hosts.contains(req.getHeader("Host")))throw new ApiException(403,"HOST_REJECTED","仅允许本机访问");
            String path=req.getRequestURI();
            if(path.startsWith("/api/")) {
                String origin=req.getHeader("Origin");if(origin!=null&&!hosts.stream().anyMatch(h->origin.equals("http://"+h)))throw new ApiException(403,"ORIGIN_REJECTED","不允许跨站请求");
                long limit=path.startsWith("/api/docx/")?3145728:65536;
                if(req.getContentLengthLong()>limit)throw new ApiException(413,"请求过大");
                if(req.getHeader("Transfer-Encoding")!=null)throw new ApiException(400,"不支持分块请求");
            } else if(!Set.of("/","/index.html","/app.js","/style.css","/favicon.svg").contains(path))throw new ApiException(404,"NOT_FOUND","页面不存在");
            chain.doFilter(req,res);
        } catch(ApiException e) {res.setStatus(e.status);res.setContentType("application/json;charset=UTF-8");mapper.writeValue(res.getOutputStream(),Map.of("error",Map.of("code",e.code,"message",e.getMessage())));}
    }
}
