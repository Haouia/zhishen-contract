# 正式评测集（预留）

本目录为**正式评测集**预留位置（阶段⑥编制），当前为空。后端验收期间使用 `datasets/dev/` 的 `dev-v1` 开发样本。

## 规划结构

```
datasets/eval/
├── README.md           # 本说明
├── contracts/          # 12 份评测合同（与 dev 样本隔离，避免污染）
├── questions.json      # 70 道评测题，元素 {id, type, question, expected, gold_doc_ids}
└── gold/               # ground truth 标注（引文定位 + 业务状态）
```

## 与 dev 的关系

- `datasets/dev/`：开发样本（8 合同 + 30 题），冻结为 `dev-v1`，用于后端功能验收。
- `datasets/eval/`：正式评测集（12 合同 + 70 题带 ground truth），用于评测 `Recall@5` / 端到端通过率，待前端/评测计划编制后填充。

## 评测接入

编制完成后，经 `eval/retrieval_eval.py --gold` 传入含 `expected` 的标注 JSON，按真实 Recall@5 计算；详见 `datasets/FREEZE-v1.md` §4–§5。
