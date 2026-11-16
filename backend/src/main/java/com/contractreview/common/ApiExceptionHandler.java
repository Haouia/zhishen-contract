package com.contractreview.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * 全局异常处理器（T2.8）。
 *
 * <p>统一转 {@link ApiError}{@code {code,message,details}}；不向调用方泄露密钥、堆栈、
 * 数据库连接串等敏感信息（原始异常仅记服务端日志）。</p>
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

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

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception e, Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ErrorCode code = switch (status.value()) {
            case 404 -> ErrorCode.NOT_FOUND;
            default -> status.is4xxClientError() ? ErrorCode.VALIDATION_ERROR : ErrorCode.INTERNAL_ERROR;
        };
        return super.handleExceptionInternal(e, ApiError.of(code), headers, status, request);
    }

    /** 依赖服务连接失败或超时：503，调用方可稍后重试。 */
    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<ApiError> handleDependencyUnavailable(ResourceAccessException e) {
        log.warn("依赖服务调用失败", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiError.of(ErrorCode.INTERNAL_ERROR, "依赖服务暂不可用，请稍后重试"));
    }

    /** 兜底：500，仅返回稳定错误码，不泄露堆栈。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleGeneric(Exception e) {
        log.error("未处理异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiError.of(ErrorCode.INTERNAL_ERROR));
    }
}
