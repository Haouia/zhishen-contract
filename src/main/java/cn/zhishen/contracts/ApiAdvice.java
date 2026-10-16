package cn.zhishen.contracts;

import java.util.Map;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.*;
import org.slf4j.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.MissingServletRequestParameterException;

@RestControllerAdvice
public class ApiAdvice {
    private static final Logger LOG=LoggerFactory.getLogger(ApiAdvice.class);
    private ResponseEntity<?> error(int status,String code,String message){return ResponseEntity.status(status).body(Map.of("error",Map.of("code",code,"message",message)));}
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<?> api(ApiException e){return error(e.status,e.code,e.getMessage());}
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<?> uploadTooLarge(Exception e){return error(413,"FILE_TOO_LARGE","文件或上传请求超过限制");}
    @ExceptionHandler({MultipartException.class,MissingServletRequestPartException.class,MissingServletRequestParameterException.class})
    public ResponseEntity<?> invalidUpload(Exception e){return error(400,"INVALID_UPLOAD","上传请求不完整或格式不正确");}
    @ExceptionHandler({DataIntegrityViolationException.class,ConcurrencyFailureException.class})
    public ResponseEntity<?> conflict(Exception e){return error(409,"CONFLICT","数据已变化或操作冲突，请刷新后重试");}
    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> unexpected(Exception e) {
        // Never log SQL bound parameters, body, cookie or password.
        LOG.error("API failed: {}",e.getClass().getSimpleName());return error(500,"INTERNAL_ERROR","服务处理异常，请检查数据库连接或稍后重试");
    }
}
