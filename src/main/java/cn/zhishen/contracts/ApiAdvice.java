package cn.zhishen.contracts;

import java.util.Map;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.*;
import org.slf4j.*;

@RestControllerAdvice
public class ApiAdvice {
    private static final Logger LOG=LoggerFactory.getLogger(ApiAdvice.class);
    private ResponseEntity<?> error(int status,String code,String message){return ResponseEntity.status(status).body(Map.of("error",Map.of("code",code,"message",message)));}
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<?> api(ApiException e){return error(e.status,e.code,e.getMessage());}
    @ExceptionHandler({DataIntegrityViolationException.class,ConcurrencyFailureException.class})
    public ResponseEntity<?> conflict(Exception e){return error(409,"CONFLICT","数据已变化或操作冲突，请刷新后重试");}
    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> unexpected(Exception e) {
        // Never log SQL bound parameters, body, cookie or password.
        LOG.error("API failed: {}",e.getClass().getSimpleName());return error(500,"INTERNAL_ERROR","服务处理异常，请检查数据库连接或稍后重试");
    }
}
