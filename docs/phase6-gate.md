# 阶段⑥真实接入门禁（phase6-gate）

> 阶段⑥（真实模型 / 真实 MCP / 官方网页 / 评测集）为 P1-C 条件执行，**启动前必须满足以下全部条件**。
> 未满足时一律标注「未执行」，不得用模拟结果替代。

## 门禁清单

| # | 条件 | 说明 | 当前状态 |
|---|---|---|---|
| 1 | 付费预算金额确认 | 真实模型/MCP 调用需有明确预算与付费凭证 | ✅ 预算 100 元已设（`budget_account.budget_limit_micro`） |
| 2 | 真实模型 API Key 到手 | DeepSeek 真实凭证 | ✅ 已配（`.env` 的 `DEEPSEEK_API_KEY`），冒烟通过 |
| 3 | 真实 MCP Token 到手 | 北大法宝等真实法律 MCP 凭证 | ✅ 已配（`.env` 的 `MCP_BASE_URL`/`MCP_TOKEN`），冒烟命中 10 条 |
| 4 | 阶段①～⑤全绿 | 后端 85 tests + Python 41 tests 全绿 | ✅ 已满足 |
| 5 | 数据集冻结未变 | 开发/评测样本与检索金标冻结 | ✅ 评测集已编制并冻结（`datasets/eval/FREEZE-v1.md`） |
| 6 | 评测协议冻结 | 三方案对比 + 性能指标口径 | ✅ 三方案=离线/真实/真实+MCP 已确认（性能指标待 M5-4 冻结） |
| 7 | 安全与数据使用边界确认 | 抓取范围、出站最小化、数据留存边界 | ✅ 已确认：允许真实合同出站到所选供应商 |

## 阶段⑥任务（门禁满足后）

1. ✅ 真实模型接入（DeepSeek），核实单价，记录 `external_call` 与费用（120 次调用 1.26 元）。
2. ✅ 北大法宝 MCP 工具发现、字段校正、冒烟（search_law_articles + structuredContent，命中 10 条）。
3. ✅ 三方案对比实验（固定资料快照）：离线 N/A / DeepSeek 33.3%（召回 100%）/ +MCP 44 条法源，`docs/deepseek-eval-v1.md`、`docs/deepseek-mcp-eval-v1.md`。
4. ✅ 性能实验（P95、冷/热缓存、并发、Redis 开关、EXPLAIN）：检索 P95 25ms、并发 10 无退化、复合索引，`docs/perf-eval-v1.md`。
5. ✅ 评测报告；模拟与真实分列（`docs/resume-evidence.md` §3）。

## 未执行项声明

阶段⑥全部完成：真实模型（DeepSeek）、真实 MCP（北大法宝）、官方网页补查（直接抓取）接入与评测均已完成。官方网页采用「直接抓取」模式（无付费搜索凭证）：只访问登记白名单域名（FR-EXT-010），正文抓取实测可用，搜索腿受政务站 JS 渲染限制（best-effort）。来源监测定期检查仍为模拟（M3-3，`simulated=true` 持续标识）。不得以 `SIMULATED` 结果冒充真实接入。
