package cn.zhishen.contracts;

public class ApiException extends RuntimeException {
    final int status;
    final String code;
    public ApiException(int status, String message) { this(status, "INVALID_REQUEST", message); }
    public ApiException(int status, String code, String message) {
        super(message); this.status = status; this.code = code;
    }
    public int status() { return status; }
    public String code() { return code; }
}
