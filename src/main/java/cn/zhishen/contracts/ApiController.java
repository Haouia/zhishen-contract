package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.servlet.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.beans.factory.annotation.Value;
import java.util.*;

@RestController
@RequestMapping("/api")
public class ApiController {
    private final ApiService api;private final ObjectMapper mapper;private final boolean secure;
    public ApiController(ApiService api,ObjectMapper mapper,@Value("${app.session.secure}")boolean secure){this.api=api;this.mapper=mapper;this.secure=secure;}
    @RequestMapping(value="/**",method={RequestMethod.GET,RequestMethod.POST,RequestMethod.PATCH,RequestMethod.DELETE})
    public ResponseEntity<?> handle(HttpServletRequest request) throws Exception {
        byte[] body=request.getInputStream().readNBytes(65537);
        if(body.length>65536)throw new ApiException(413,"请求过大");
        if(body.length>0&&(request.getContentType()==null||!request.getContentType().toLowerCase(Locale.ROOT).matches("application/json(?:\\s*;.*)?")))throw new ApiException(415,"只支持JSON请求");
        Map<String,Object> data=Map.of();
        if(body.length>0) {
            try {var tree=mapper.readTree(body);if(tree==null||!tree.isObject())throw new IllegalArgumentException();data=mapper.convertValue(tree,new TypeReference<Map<String,Object>>(){});}
            catch(Exception e){throw new ApiException(400,"INVALID_JSON","请求必须是合法JSON对象");}
        }
        if("GET".equals(request.getMethod())) {
            data=new LinkedHashMap<>(data);
            for(var entry:request.getParameterMap().entrySet()) {
                if(entry.getValue().length!=1)throw new ApiException(400,"查询参数不可重复");
                data.put(entry.getKey(),entry.getValue()[0]);
            }
        }
        String token="";if(request.getCookies()!=null)for(var c:request.getCookies())if(c.getName().equals("session"))token=c.getValue();
        Map<String,Object> result=new LinkedHashMap<>(api.handle(request.getMethod(),request.getRequestURI(),data,token,request.getHeader("X-CSRF-Token"),request.getParameter("format")));
        var response=ResponseEntity.status(Boolean.TRUE.equals(result.get("queued"))?202:200);
        if(result.containsKey("_cookie")) {String value=(String)result.remove("_cookie");response.header(HttpHeaders.SET_COOKIE,ResponseCookie.from("session",value).httpOnly(true).secure(secure).sameSite("Strict").path("/").maxAge(value.isEmpty()?0:28800).build().toString());}
        if(result.containsKey("_download"))return response.header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\""+result.get("_filename")+"\"").contentType(MediaType.parseMediaType((String)result.get("_type"))).body(Values.bytes((String)result.get("_download")));
        return response.body(result);
    }
}
