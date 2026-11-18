package com.contractreview.agent;

/**
 * 运行配额上限（单一事实源，B5）。
 *
 * <p>此前 8/16/1/2/3 分散在 Java 计数 SQL、{@link com.contractreview.api.internal.GatewayController}
 * 下发的 limits、以及 Python {@code agent.py} 三处，任一处漏改会静默不一致。现由本类唯一给出：
 * Java 计数 SQL 用参数引用，限值经网关下发给 Python，Python 只读不写。</p>
 *
 * <p>边界语义（三者一致表达「至多 N 次」）：Python 在 {@code rounds >= N} 时拒绝，
 * Java {@code WHERE counter < N} 允许把计数推到 N，DB CHECK 用 {@code <= N} 兜底。</p>
 */
public final class RunLimits {

    /** 模型轮次上限：至多 8 轮模型请求。 */
    public static final int MODEL_ROUNDS = 8;

    /** 工具调用上限：至多 16 次。 */
    public static final int TOOL_CALLS = 16;

    /** 结构校验重试上限：至多 1 次。 */
    public static final int STRUCTURE_RETRIES = 1;

    /** MCP/网页搜索合计上限：至多 2 次。 */
    public static final int SEARCHES = 2;

    /** 逐条款审查按议题去重，每次审查最多检索 16 个议题。 */
    public static final int REVIEW_SEARCHES = 16;

    /** 补查获取合计上限：至多 3 次。 */
    public static final int FETCHES = 3;

    private RunLimits() {
    }
}
