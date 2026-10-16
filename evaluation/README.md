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
