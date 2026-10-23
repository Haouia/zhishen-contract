# B3 离线质量评测

本目录只包含虚构小样本与本地预测。评测结果用于提示词／模型替换回归，不是法律意见、法律质量认证或真实模型能力证明。

## 运行

在项目根目录执行：

```powershell
python python-assistant/evaluate_reports.py `
  --predictions evaluation/mock-predictions-v1.json `
  --output verification/phase6-b3-offline-quality.json

python -m unittest discover -s tests -p 'test_quality_evaluator.py' -v
```

CLI 只读取 `--labels`（默认 `evaluation/offline-quality-labels-v1.json`）和 `--predictions` 指定的本地 JSON；代码没有网络或模型调用。`--output` 省略时只向标准输出打印 JSON。

随附的 `mock-predictions-v1.json` 是按标签手工构造的确定性参考答案，因此满分只说明评测器和固定样例可重复运行，不能解释为 DeepSeek 或其他真实模型的效果。

## 数据协议

标注集记录：

- `dataset_version`、`policy_version`、`prompt_version`；
- 每个案例的 `case_id`、`debug`／`acceptance` 分组、虚构正文和用途；
- 权威提示词中的五个规则及其 `RISK`、`NO_ISSUE`、`UNCERTAIN` 人工标签；
- `RISK` 标签的一个或多个可接受原文证据片段。

预测文件可包含多个 `runs`。每个 run 必须记录唯一 `run_id`、`prediction_source`、`model_version`、`prompt_version` 和逐案例 `output`。`output` 使用线上一致的五项、七字段结果结构。来源只能是：

- `mock`：确定性模拟结果；
- `fake_http`：本机假 HTTP 服务结果；
- `real`：真实模型结果，必须填写非空 `consent_reference`，用于关联人工调用同意记录。

三类来源在报告中分别展示；未提供的来源保留为空数组，不会被伪造为已评测。

## 计分规则

- 混淆矩阵和每类 precision／recall／F1 以五项检查展开，标签为 `RISK`、`NO_ISSUE`、`UNCERTAIN`；预测为 `MISSING` 或 `INVALID` 时也在矩阵中显式保留。
- `macro_f1` 是三个人工标签 F1 的算术平均值；分母为零时该项记 `0.0`。
- 结构合规率以案例为分母；任一字段、规则、枚举、段落编号或证据引用不合规，则整个案例结构不合规。
- 证据匹配率只以人工标记为风险且提供可接受证据的检查项为分母。
- 案例成功要求结构合规、五项标签全部正确且应核对的风险证据命中；缺失、重复或非法预测不会被丢弃，按失败计入相应分母并在报告中列出。

当前七例刻意保持很小，并分开标记调试集和验收集。后续扩充或修订标签应升级 `dataset_version`，不能用同一验收结果反复调参后仍宣称为独立评测。

## P5 补充：逐规则和分组结果

`groups` 保留全量汇总，用于兼容原有回归。新增 `split_groups.debug` 和 `split_groups.acceptance`，分别使用各自案例作为分母；缺失、重复或非法预测仍计入失败，另一分组的高分不能补偿本分组缺失。原始 run 的重复、未知案例和非法条目检查结果仍在每个分组中保留，不能因选组隐藏文件级问题。

每个 run 新增 `per_rule`：分别给出五项规则的混淆矩阵、三类 precision/recall/F1、风险漏检和误报，以及原文证据匹配。`risk_miss` 的分母为该规则人工标签 RISK 的项数，预测为其他任何结果（包括 UNCERTAIN、MISSING、INVALID）均计为漏检；`risk_false_alarm` 的分母为 NO_ISSUE 和 UNCERTAIN 的项数，预测 RISK 计为误报。缺少风险或非风险样本时 total=0，rate=0.0 仅是算术约定，不能作为达标依据。

`prompt_version_matches_dataset` 明确标记预测提示版本是否等于标注集预定版本。为保留跨提示版本的开发比较，评测器仍输出差异版本的分数；商业验收必须拒绝未重新批准的版本，不得只读取分数。

现有 `acceptance` 四例已经公开且由开发者使用过，仅是历史分组名，**不能作为独立盲测**。本轮补充指标不更改冻结的 `verification/phase6-b3-offline-quality.json`。独立数据、角色分工、建议样本量/阈值和待签收项见[文档 27](../docs/27-P5独立质量盲测执行协议.md)。

## AI 助手开发集

`assistant-development-v1.json` 为另行编写的 12 份虚构技术服务合同，含八项要素、五项检查和单段候选标签。`repeat_case_ids` 计划将 01、05、09 各重复一次，最多 15 次。它是公开开发回归集；`expected` 不是独立标注或法律质量结论。

```powershell
python python-assistant/evaluate_assistant.py --predictions verification/ai-assistant/live-predictions.json --output verification/ai-assistant/live-quality-metrics.json
python -m unittest discover -s tests -p 'test_assistant_evaluator.py'
```

该评测器离线运行，按样例、要素和规则记录标签匹配、漏报／误报、耗时与候选数。失败输出仍计入已尝试样例的分母，计划但未尝试的调用另列 `unattempted_runs`；原文值采用包含标注值的连续引用匹配，不能解释为语义准确率。候选始终标为 `PENDING_HUMAN_REVIEW`。

本轮真实验证在第 7 次因无效输出及未决费用停止，后续 8 次未执行；不得将未尝试的提示注入和重复运行写成通过。金额缺失、冲突及片段边界等标签仍有口径问题，原 v1 与原始预测保留，后续另建经复核的 v2。记录与商业边界见[文档 31](../docs/31-AI助手实施与开发验收.md)。
