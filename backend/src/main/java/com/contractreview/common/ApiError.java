package com.contractreview.common;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一错误响应体（T2.8：统一 {@code ApiError{code,message,details}}）。
 *
 * <p>约束：不得把密钥、堆栈、数据库连接串等敏感信息放入 {@code message} 或
 * {@code details}；外部调用的原始异常仅记日志，响应只保留脱敏后的 {@code code}。</p>
 *
 * @param code    稳定错误码（见 {@link ErrorCode}）
 * @param message 面向调用方的简要说明
 * @param details 附加定位信息（如字段名、资源 ID），可为空
 */
public record ApiError(String code, String message, Map<String, Object> details) {

    public ApiError {
        details = details == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }

    public static ApiError of(ErrorCode errorCode) {
        return new ApiError(errorCode.code(), errorCode.defaultMessage(), Collections.emptyMap());
    }

    public static ApiError of(ErrorCode errorCode, String message) {
        return new ApiError(errorCode.code(), message, Collections.emptyMap());
    }

    public static ApiError of(ErrorCode errorCode, String message, Map<String, Object> details) {
        return new ApiError(errorCode.code(), message, details);
    }
}
