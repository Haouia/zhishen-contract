# DeepSeek 真实模型审查评测（deepseek-eval-v1）

> 阶段⑥ M5-3「三方案对比」之**真实模型臂**。模型：`deepseek-chat`（OpenAI 兼容 `/chat/completions`，
> function calling / tool_calls）。评测集：`datasets/eval`（12 合同 × 5 维度 = 60，冻结 `FREEZE-v1`）。
> 复算脚本：`eval/run_review_experiment.py`；原始数据：`datasets/eval/review-experiment-v1.json`。

## 1. 汇总

| 指标 | 值 |
|---|---|
| 合同数 | 12（12 全部产出 findings） |
| 维度判定数 | 60 |
| 准确率 | **33.3%（20/60）** |
| 漏报（真风险判 NO_ISSUE） | **0** |
| 误报（无风险判 RISK/MISSING） | 34 |
| 不确定（UNCERTAIN） | 6 |
| 召回（Recall，18 真风险） | **100%（18/18）** |
| 精度（Precision，命中/全部 RISK 标注） | **34.6%（18/52）** |
| F1 | 0.51 |

## 2. 逐维度

| 维度 | 真风险数 | 召回 | 漏报 | 误报 | 正确 NO_ISSUE | 不确定 |
|---|---|---|---|---|---|---|
| PAYMENT | 5 | 100% | 0 | 6 | 0 | 1 |
| DELIVERY | 3 | 100% | 0 | 6 | 0 | 3 |
| ACCEPTANCE | 4 | 100% | 0 | 8 | 0 | 0 |
| IP | 3 | 100% | 0 | **9** | 0 | 0 |
| LIABILITY | 3 | 100% | 0 | **5** | 2 | 2 |

## 3. 逐合同

| 合同 | 画像 | 一致率 | 命中 | 漏报 | 误报 | 不确定 |
|---|---|---|---|---|---|---|
| eval-01 上游回款依赖 | PAYMENT | 0.4 | 2 | 0 | 3 | 0 |
| eval-02 无限增项 | DELIVERY | 0.2 | 1 | 0 | 4 | 0 |
| eval-03 单方满意验收 | ACCEPTANCE | 0.2 | 1 | 0 | 2 | 2 |
| eval-04 未付款即转移IP | IP | 0.2 | 1 | 0 | 3 | 1 |
| eval-05 责任上限缺失 | LIABILITY | 0.2 | 1 | 0 | 4 | 0 |
| eval-06 付款交付双问题 | PAYMENT、DELIVERY | 0.4 | 2 | 0 | 3 | 0 |
| eval-07 验收责任双问题 | ACCEPTANCE、LIABILITY | 0.4 | 2 | 0 | 2 | 1 |
| eval-08 全维度问题 | 全部 5 项 | **1.0** | 5 | 0 | 0 | 0 |
| eval-09 正常合同 | （无） | **0.0** | 0 | 0 | 5 | 0 |
| eval-10 付款期限矛盾 | PAYMENT | 0.2 | 1 | 0 | 4 | 0 |
| eval-11 既有技术混淆 | IP | 0.4 | 2 | 0 | 3 | 0 |
| eval-12 无限期等待 | PAYMENT、ACCEPTANCE | 0.4 | 2 | 0 | 1 | 2 |

## 4. 结论与解读

1. **典型保守型审查**：召回 100%（0 漏报）但精度仅 34.6%。模型把所有「可能有问题」的条款都标成 RISK，
   从不漏报，也几乎不确认「无问题」（42 个无风险项仅 2 个判 NO_ISSUE）。
2. **误报集中在 IP（9）与 ACCEPTANCE（8）**：知识产权与验收条款最容易被过度敏感地标风险。
3. **全风险合同全对（eval-08 = 1.0）、干净合同全错（eval-09 = 0.0）**：说明模型在「找问题」上可靠，
   在「确认没问题」上不可靠。
4. **与产品设计互补**：审查产出 `AWAITING_APPROVAL` 后由人工确认（accept/reject），
   保守倾向意味着更多人工复核量，但不漏风险——对「技术服务承接方自查」场景可接受，
   对「低人工介入」场景则需提示词调优或阈值后处理。

## 5. 过程中发现并修复的缺陷（真实模型才暴露）

- **数字占位校验误杀列表编号**：`validate_review` 的数字检查把（1）（2）列表编号误判为「新增金额/期限」，
  导致真实 LLM 的修订候选被连续两次拒绝（「工具执行连续失败」），离线替身因样本未用列表编号而从未暴露。
  修复：个位整数放行、两位数/小数/千分位仍须占位（`python-service/contract_service/schema.py`）。
  回归测试：`python-service/tests/test_schema.py`（4 例）。修复后 12/12 合同均产出 findings。
- 数据文件：修复前后原始结果分别留档 `datasets/eval/review-experiment-v1-before-fix.json` 与
  `review-experiment-v1.json`。

## 6. 三方案对比口径

| 臂 | 结果 | 说明 |
|---|---|---|
| 离线替身 | 对评测集 **N/A** | `offline-samples.json` 仅绑定 1 个 dev 样本；12 份 eval 合同未绑定 → `SAMPLE_NOT_BOUND` 拒绝。体现离线方案的固有边界。 |
| 真实 DeepSeek | 本报告（33.3%，召回 100%） | 覆盖任意合同，但保守误报。 |
| 真实 DeepSeek + MCP 补查 | 见 `docs/deepseek-mcp-eval-v1.md` | MCP 不改变五项判断，只对 RISK 项补法规引用，衡量补查召回。 |
