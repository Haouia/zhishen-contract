# 正式评测集（阶段⑥，已编制并冻结）

本目录为**正式评测集**（12 合同 + 70 题带 ground truth），由 `gen_eval.py` 生成，冻结清单见 `FREEZE-v1.md`（SHA-256 锁定）。

## 结构

```
datasets/eval/
├── README.md           # 本说明
├── gen_eval.py         # 生成脚本（幂等，重新生成需重冻结）
├── FREEZE-v1.md        # 冻结清单（产物 SHA-256 + 合同 issue 画像）
├── contracts/          # 12 份评测合同（eval-01~12，TXT + meta.json）
├── questions.json      # 70 道评测题（60 审查 + 10 知识，含 ground truth）
└── kb.json             # 评测知识库（10 块，知识题金标指向其 docId）
```

## 与 dev 的关系

- `datasets/dev/`：开发样本（8 合同 + 30 题），冻结为 `dev-v1`，用于后端功能验收与调参。
- `datasets/eval/`：正式评测集（12 合同 + 70 题带 ground truth），用于阶段⑥「三方案对比」与端到端通过率评测。

> **自编评测集**：合同与题目均为模拟内容（`gen_eval.py` 内定义），与开发集隔离；不宣称真实合同或外部标注数据。

## 评测接入

- 审查题：ground truth 为 `expected.findings[rule_id] ∈ {RISK, NO_ISSUE}`，按合同 `issues` 画像判定。
- 知识题：ground truth 为 `expected.goldDocIds`，可接入 `eval/retrieval_eval.py` 计算真实 Recall@5。

## 重新生成

```bash
uv run python datasets/eval/gen_eval.py
```

重新生成会覆盖产物并更新 `FREEZE-v1.md` 的 SHA-256（即重新冻结）。

