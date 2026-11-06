package com.contractreview.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理器（T2.8）。
 *
 * <p>统一转 {@link ApiError}{@code {code,message,details}}；不向调用方泄露密钥、堆栈、
 * 数据库连接串等敏感信息（原始异常仅记服务端日志）。</p>
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /** 业务冲突/资源不存在：按错误码映射 HTTP 状态。 */
    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiError> handleConflict(ConflictException e) {
        HttpStatus status = e.errorCode() == ErrorCode.NOT_FOUND
                ? HttpStatus.NOT_FOUND
                : HttpStatus.CONFLICT;
        return ResponseEntity.status(status).body(ApiError.of(e.errorCode(), e.getMessage()));
    }

    /** 参数/状态非法（编程错误）：400。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleIllegalArgument(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(ApiError.of(ErrorCode.VALIDATION_ERROR, e.getMessage()));
    }

    /** 兜底：500，仅返回稳定错误码，不泄露堆栈。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleGeneric(Exception e) {
        log.error("未处理异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiError.of(ErrorCode.INTERNAL_ERROR));
    }
}
