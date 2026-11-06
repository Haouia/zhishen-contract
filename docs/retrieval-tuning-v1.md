# 检索调参对比报告 v1

- 生成日期：2026-11-05
- 方法：keyword, vector, hybrid（top_k=5）
- 评测方式：自检索对账（chunk 前 20 字查询召回自身）
- 嵌入模型：BAAI/bge-small-zh-v1.5
- 降级状态：是（字符计数嵌入 + 内存余弦，仅开发对比）
- RRF k=60；BM25 k1=1.5, b=0.75

## 三组 Recall@5 对比

| 方法 | Recall@5 |
|---|---|
| keyword | 1.0000 |
| vector | 1.0000 |
| hybrid | 1.0000 |

## 开发题定性样例（前 5 题，无 ground truth，仅人工对比 top-5 docId）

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

- 本报告基于开发样本（演示夹具）自检索对账；真实语义区分度需阶段⑥评测集（12 合同 + 70 题带 ground truth）。
- `--gold <标注.json>` 预留正式评测集接口（元素含 `query` 与 `expected` docId 列表），传入后按真实 Recall@5 计算。
