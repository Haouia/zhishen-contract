# 检索调参对比报告 v1

- 生成日期：2026-11-09
- 方法：keyword, vector, hybrid（top_k=5）
- 评测方式：自检索对账（chunk 前 20 字查询召回自身） + 真实 Recall@5（开发题金标 5 题）
- 嵌入模型：BAAI/bge-small-zh-v1.5
- 降级状态：是（字符计数嵌入 + 内存余弦，仅开发对比）
- RRF k=60；BM25 k1=1.5, b=0.75

## 自检索对账 Recall@5（管线验证，非语义区分度）

> 以每个 chunk 前 20 字为查询，统计「召回自身」的比例，仅验证检索管线连通。

| 方法 | Recall@5 |
|---|---|
| keyword | 1.0000 |
| vector | 1.0000 |
| hybrid | 1.0000 |

## 真实 Recall@5（开发集金标，语义区分度）

> 以 5 道带 expectedDocIds 金标的开发题为 ground truth，top-k 命中任一金标即计 1。
> 开发集为演示夹具，非阶段⑥评测集（12 合同 + 70 题）。

| 方法 | Recall@5 |
|---|---|
| keyword | 1.0000 |
| vector | 1.0000 |
| hybrid | 1.0000 |

## 开发题定性样例（前 5 题，仅人工对比 top-5 docId）

### q011 · 技术开发合同的验收标准一般应如何约定？

- **keyword**: `['snap-guide:0001', 'snap-civil:0001', 'snap-guide:0002', 'snap-civil:0002', 'snap-civil:0004']`
- **vector**: `['snap-guide:0001', 'snap-civil:0004', 'snap-civil:0003', 'snap-guide:0004', 'snap-guide:0002']`
- **hybrid**: `['snap-guide:0001', 'snap-civil:0004', 'snap-guide:0002', 'snap-civil:0001', 'snap-civil:0003']`

### q012 · 逾期付款的违约责任通常包含哪些要素？

- **keyword**: `['snap-guide:0002', 'snap-civil:0003', 'snap-civil:0001', 'snap-labor:0002', 'snap-civil:0004']`
- **vector**: `['snap-guide:0002', 'snap-civil:0004', 'snap-civil:0001', 'snap-labor:0002', 'snap-civil:0003']`
- **hybrid**: `['snap-guide:0002', 'snap-civil:0001', 'snap-civil:0004', 'snap-civil:0003', 'snap-labor:0002']`

### q013 · 知识产权的归属与授权有什么区别？

- **keyword**: `['snap-guide:0004', 'snap-guide:0002', 'snap-guide:0001', 'snap-guide:0003', 'snap-labor:0002']`
- **vector**: `['snap-guide:0004', 'snap-civil:0003', 'snap-labor:0002', 'snap-civil:0002', 'snap-guide:0002']`
- **hybrid**: `['snap-guide:0004', 'snap-guide:0002', 'snap-labor:0002', 'snap-civil:0003', 'snap-guide:0001']`

### q014 · 责任限制条款中赔偿上限的设置要点是什么？

- **keyword**: `['snap-guide:0004', 'snap-labor:0002', 'snap-civil:0004', 'snap-guide:0002', 'snap-civil:0001']`
- **vector**: `['snap-guide:0002', 'snap-civil:0004', 'snap-civil:0001', 'snap-civil:0003', 'snap-guide:0004']`
- **hybrid**: `['snap-guide:0002', 'snap-civil:0004', 'snap-guide:0004', 'snap-civil:0001', 'snap-labor:0002']`

### q015 · 技术服务合同与承揽合同的主要区别？

- **keyword**: `['snap-guide:0004', 'snap-guide:0001', 'snap-civil:0002', 'snap-civil:0001', 'snap-guide:0002']`
- **vector**: `['snap-civil:0003', 'snap-labor:0002', 'snap-guide:0001', 'snap-civil:0001', 'snap-civil:0002']`
- **hybrid**: `['snap-guide:0001', 'snap-civil:0002', 'snap-civil:0001', 'snap-civil:0003', 'snap-guide:0004']`

## 结论

- 「自检索对账 Recall@5」只证明检索管线连通，不代表语义区分度；语义质量以「真实 Recall@5」为准。
- 本报告基于开发样本（演示夹具）；真实评测集（12 合同 + 70 题带 ground truth）阶段⑥才编制。
