package com.contractreview.common;

/**
 * 业务冲突异常（携带稳定错误码）。
 *
 * <p>用于幂等键异摘要、乐观状态迁移冲突等场景；API 层全局异常处理器据此转
 * {@link ApiError}（HTTP 409），不向调用方泄露堆栈。</p>
 */
public class ConflictException extends RuntimeException {

    private final ErrorCode errorCode;

    public ConflictException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }
}
