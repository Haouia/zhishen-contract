package com.contractreview.common;

/**
 * 统一业务错误码。
 *
 * <p>跨 Java↔Python 双服务共享的稳定字符串编码，冻结于契约 v1（阶段② T2.4）。
 * 中文默认消息仅作开发期提示，接口层不得据此拼装用户可见文案（展示层再映射）。</p>
 *
 * <p>错误码按域划分：通用 / 解析（F1 parse）/ 模型网关 / 工具 / 恢复。</p>
 */
public enum ErrorCode {

    // ── 通用 ────────────────────────────────────────────────
    VALIDATION_ERROR("VALIDATION_ERROR", "参数校验失败"),
    NOT_FOUND("NOT_FOUND", "资源不存在"),
    CONFLICT("CONFLICT", "资源冲突"),
    INTERNAL_ERROR("INTERNAL_ERROR", "内部错误"),
    UNAUTHORIZED("UNAUTHORIZED", "内部网关鉴权失败"),

    // ── 合同解析（F1 parse，Python documents.parse_document 边界） ──
    FILE_TOO_LARGE("FILE_TOO_LARGE", "文件超过大小上限（10 MiB）"),
    PAGE_LIMIT("PAGE_LIMIT", "文档超过页数上限（30 页）"),
    TEXT_LIMIT("TEXT_LIMIT", "正文超过字符上限（20000 字符）"),
    ENCRYPTED("ENCRYPTED", "不支持加密文档"),
    SCANNED("SCANNED", "不支持扫描件/无文本层文档"),
    UNSUPPORTED_REVISIONS("UNSUPPORTED_REVISIONS", "不支持含修订记录的文档"),
    PARSE_ERROR("PARSE_ERROR", "文档解析失败"),

    // ── 模型网关（F1 model/call，T2.6） ─────────────────────
    CALL_CONFLICT("CALL_CONFLICT", "同步骤号但请求指纹不一致，拒绝复用"),
    UNCERTAIN_CALL("UNCERTAIN_CALL", "外部调用发送结果不明，需人工核对"),
    BUDGET_EXCEEDED("BUDGET_EXCEEDED", "预算不足，未发送调用"),
    SAMPLE_NOT_BOUND("SAMPLE_NOT_BOUND", "非绑定样本，OFFLINE 审查被拒"),
    MODEL_DISABLED("MODEL_DISABLED", "模型已禁用"),
    MODEL_NOT_IMPLEMENTED("MODEL_NOT_IMPLEMENTED", "真实模型接入待阶段⑥"),
    MODEL_ERROR("MODEL_ERROR", "真实模型调用失败"),

    // ── 工具（F1 tools/execute，T2.4 仅 4 个审查工具） ──────
    TOOL_NOT_ALLOWED("TOOL_NOT_ALLOWED", "工具未在当前任务授权清单内"),
    TOOL_DISABLED("TOOL_DISABLED", "工具已禁用"),
    LIMIT_EXCEEDED("LIMIT_EXCEEDED", "计数达到执行上限"),

    // ── 重启恢复（T2.7） ────────────────────────────────────
    RECOVERY_NO_CHECKPOINT("RECOVERY_NO_CHECKPOINT", "无检查点，禁止盲重放"),

    // ── 知识库/RAG（阶段③，契约 v2） ─────────────────────────
    GATEWAY_UNREACHABLE("GATEWAY_UNREACHABLE", "Java 网关不可达"),

    // ── 法律 MCP 补查（阶段⑤ T5.2，external_call/supplement_attempt 错误分类） ──
    // 注意：以下错误不阻塞本地问答——MCP 不可用时补查如实记失败、本地问答继续。
    MCP_AUTH("MCP_AUTH", "MCP 鉴权失败（401/403）"),
    MCP_RATE_LIMIT("MCP_RATE_LIMIT", "MCP 限流（429）"),
    MCP_TIMEOUT("MCP_TIMEOUT", "MCP 调用超时"),
    MCP_SCHEMA_CHANGED("MCP_SCHEMA_CHANGED", "MCP 响应字段变化"),
    MCP_NO_CONTENT("MCP_NO_CONTENT", "MCP 响应缺正文"),
    MCP_UNAVAILABLE("MCP_UNAVAILABLE", "MCP 服务不可达"),

    // ── 官方网页补查（阶段⑥ M5，external_call/supplement_attempt 错误分类） ──
    // 注意：与 MCP 相同，失败不阻塞本地问答——网页不可用时补查如实记失败、本地问答继续。
    OFFICIAL_WEB_UNREACHABLE("OFFICIAL_WEB_UNREACHABLE", "官方网页来源不可达"),
    OFFICIAL_WEB_TIMEOUT("OFFICIAL_WEB_TIMEOUT", "官方网页抓取超时"),
    OFFICIAL_WEB_BLOCKED("OFFICIAL_WEB_BLOCKED", "官方网页未登记/路径越权/反爬拒绝"),
    OFFICIAL_WEB_PARSE("OFFICIAL_WEB_PARSE", "官方网页正文解析失败");

    private final String code;
    private final String defaultMessage;

    ErrorCode(String code, String defaultMessage) {
        this.code = code;
        this.defaultMessage = defaultMessage;
    }

    public String code() {
        return code;
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    /** 按稳定字符串编码反查（跨服务错误码透传，未命中时为空）。 */
    public static java.util.Optional<ErrorCode> fromCode(String code) {
        for (ErrorCode e : values()) {
            if (e.code.equals(code)) {
                return java.util.Optional.of(e);
            }
        }
        return java.util.Optional.empty();
    }
}
