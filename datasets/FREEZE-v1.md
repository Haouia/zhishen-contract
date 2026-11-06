# 数据集冻结 · dev-v1

整理日期：2026年11月05日。本文锁定开发样本数据集的首个版本，作为阶段④起「合同样本绑定」与阶段⑥评测的基准。当前为纯后端范围，冻结的是**目录结构与开发样本**，正式评测集（12 合同 + 70 题带 ground truth）留待前端/评测计划编制。

## 1. 冻结版本

| 项 | 值 |
|---|---|
| 版本标签 | `dev-v1` |
| 样本合同数 | 8（dev-01 … dev-08，DOCX） |
| 评测题数 | 30（review 13 / knowledge 11 / edge 6） |
| `questions.json` SHA-256 | `84e5a7b2bf2f3c8924b26ef7ba25c4e518d709c40b2a9204f83b5c09d86c9f77` |
| `bindings.json` SHA-256 | `08f22c2f8142b3758de90a362df3e783e4e73c7c016fbda7daf25fe653fe028f` |

## 2. 目录结构

```
datasets/
├── FREEZE-v1.md              # 本文档（冻结基准）
├── dev/                      # 开发样本（阶段① T1.5，已冻结）
│   ├── README.md             # 样本说明
│   ├── bindings.json         # 合同样本 → content_sha256 绑定（OFFLINE 审查命中依据）
│   ├── questions.json        # 30 道开发题（review/knowledge/edge）
│   ├── contracts/            # dev-01 … dev-08.docx + *.meta.json
│   ├── gen_dev.py            # 样本生成脚本
│   └── offline-reports/      # 离线演示审查报告（dev-01-report.json）
└── eval/                     # 正式评测集（预留，阶段⑥编制）
    └── README.md             # 结构说明，见下
```

## 3. 冻结口径

- `bindings.json`：每个样本合同一条绑定，`contract_file` + `content_sha256` + `report_file`；创建 OFFLINE 审查任务时，合同版本 `content_sha256` 必须命中本绑定，否则返回 `SAMPLE_NOT_BOUND`。
- `questions.json`：数组元素 `{id, type, question}`，`type ∈ {review, knowledge, edge}`；`review` 对应合同审查、`knowledge` 对应知识库问答、`edge` 对应边界/补查用例。
- 上述两个 JSON 文件的 SHA-256 为**原始字节**哈希（`hashlib.sha256(open(p,'rb').read())`），不经过规范化排序。

## 4. 检索评测方法（阶段③ T3.5 已落地）

评测脚本在仓库根 `eval/`（工具代码，非数据集），对比三组检索并输出 `docs/retrieval-tuning-v1.md`：

| 方法 | 实现 | 指标 |
|---|---|---|
| keyword | BM25（jieba 分词） | Recall@5 |
| vector | bge-small-zh-v1.5 向量（降级为字符计数嵌入） | Recall@5 |
| hybrid | RRF 融合（k=60） | Recall@5 |

- 未安装 `sentence-transformers`/`chromadb` 时降级为内存实现，报告显著标注 `degraded`，不得伪装真实索引。
- 当前以「自检索对账」（chunk 前 20 字查询召回自身）客观计算；`--gold` 已预留真实 ground truth 接口。

## 5. 正式评测集预留（阶段⑥）

`datasets/eval/` 预留给**正式评测集**：12 份评测合同 + 70 道带 ground truth 的评测题。目录结构预留为：

```
datasets/eval/
├── README.md
├── contracts/          # 12 份评测合同（与 dev 隔离，避免样本污染）
├── questions.json      # 70 道评测题，元素含 {id, type, question, expected, gold_doc_ids}
└── gold/               # ground truth 标注（引文定位 + 业务状态）
```

正式评测集编制前的后端验收继续使用 `dev-v1`；评测集冻结将升级为 `eval-v1`（新文件），**不原地修改** `dev-v1`。

## 6. 变更纪律

1. `dev-v1` 冻结后，任何样本增删/题目修改 = 新版本（如 `dev-v2`），不原地修改 `dev-v1`。
2. 变更须同步更新 `bindings.json` / `questions.json` 并重算 SHA-256，更新本文档 §1。
3. 正式评测集编制后新增 `datasets/FREEZE-v1.md` 同级的 `FREEZE-eval-v1.md`（或升级本文档），并在 `eval/retrieval_eval.py --gold` 接入 ground truth 后重跑评测。
4. 评测工具代码（根 `eval/`）与数据集（`datasets/`）分离：工具可迭代，数据集受冻结纪律约束。
