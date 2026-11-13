package com.contractreview.agent;

import com.contractreview.persistence.RunRepository;
import com.contractreview.persistence.RunRepository.RunHeader;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 工具授权清单（T2.4/T4.1）。
 *
 * <p>12 个固定业务工具按 run_type 授权：审查（REVIEW）与问答（QUESTION）各持一份允许子集。
 * 阶段⑤法律 MCP 补查两工具（search_legal_references / get_legal_reference）进入问答子集；
 * 官方网页两工具（search_official_sources / fetch_official_source）仍由网关按「整体禁用」拒绝。</p>
 *
 * <p>授权语义：清单外（阶段⑤官方网页禁用工具、未知工具）→ {@code TOOL_DISABLED}；
 * 清单内但当前任务不可用（审查调 submit_answer、问答调 submit_review）→ {@code TOOL_NOT_ALLOWED}。</p>
 */
@Component
public class ToolAllowlist {

    /** 审查工具允许子集。 */
    private static final Set<String> REVIEW_TOOLS = Set.of(
            "read_contract_blocks", "search_contract", "get_review_rules", "submit_review",
            "retrieve_knowledge", "read_reference");

    /** 问答工具允许子集（含阶段⑤法律 MCP 补查两工具 + 阶段⑥官方网页补查两工具）。
     *  问答运行不绑定合同版本：read_contract_blocks/search_contract 依赖运行绑定版本而不可用，
     *  不入选（读块/检索经 search_contract_history + read_reference 按选定范围解析）。 */
    private static final Set<String> QUESTION_TOOLS = Set.of(
            "retrieve_knowledge",
            "search_contract_history", "read_reference", "submit_answer",
            "search_legal_references", "get_legal_reference",
            "search_official_sources", "fetch_official_source");

    private final RunRepository runRepository;

    public ToolAllowlist(RunRepository runRepository) {
        this.runRepository = runRepository;
    }

    /**
     * 判定工具是否在当前任务的授权子集内（按 run_type 计算）。
     *
     * @param runId 运行 id（未找到按 REVIEW 处理，网关随后会再校验运行存在）
     * @param tool  工具名
     */
    public boolean isAllowed(String runId, String tool) {
        RunHeader run = runRepository.findRunHeader(runId).orElse(null);
        Set<String> allowed = (run != null && "QUESTION".equals(run.runType()))
                ? QUESTION_TOOLS : REVIEW_TOOLS;
        return allowed.contains(tool);
    }

    /**
     * 当前任务的允许工具清单（有序，供 context 端点下发 Python 编入 TOOL_SPECS）。
     * 顺序与 Python 侧 {@code tools.tool_specs} 保持一致，便于前端核对。
     */
    public List<String> allowedTools(String runId) {
        RunHeader run = runRepository.findRunHeader(runId).orElse(null);
        if (run != null && "QUESTION".equals(run.runType())) {
            return List.of("retrieve_knowledge",
                    "search_contract_history", "read_reference", "submit_answer",
                    "search_legal_references", "get_legal_reference",
                    "search_official_sources", "fetch_official_source");
        }
        return List.of("read_contract_blocks", "search_contract", "get_review_rules",
                "submit_review", "retrieve_knowledge", "read_reference");
    }
}
