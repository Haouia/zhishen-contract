# 性能实验（perf-eval-v1）

> 阶段⑥ M5-4 性能实验（AC-PERF-001/002/003）。复算脚本：`eval/perf_test.py`；
> 原始数据：`datasets/eval/perf-v1.json`。环境：本机单机 Java(8080)+Python(8100)+MySQL(3307)+Redis(6379)。

## 1. 检索延迟（POST /internal/retrieve，向量+BM25 融合）

| 路径 | n | P50 | P95 | P99 | max |
|---|---|---|---|---|---|
| 冷缓存（Redis miss / 直查） | 5 | 4.0ms | **80ms** | 80ms | 80ms |
| 热缓存（Redis hit） | 100 | 2.3ms | **25ms** | 27ms | 27ms |

- **P95 目标（10s）达成**：检索 P95 25~80ms，远低于十秒目标。
- Redis 缓存约 **3× 提速**（P95 80ms → 25ms）；功能回退（Redis 不可用直查）见 `scripts/test-redis-fallback.sh`。

## 2. 并发（热缓存路径，1/5/10）

| 并发 | wall(ms) | per_req mean(ms) | P95(ms) |
|---|---|---|---|
| 1 | 111.3 | 10.4 | 23.5 |
| 5 | 15.6 | 6.1 | 6.8 |
| 10 | 27.7 | 9.1 | 23.3 |

- 并发 1→10 无退化（wall 均 < 120ms），单机 Python 检索路径线程安全、无锁竞争热点。

## 3. EXPLAIN 索引（contract_block 三条热查询）

| 查询 | type | key | rows | Extra |
|---|---|---|---|---|
| `block_id IN (...)`（read_contract_blocks） | range | uk_cb_version_block | 2 | Using where; Using index |
| `ORDER BY seq_no`（全文） | ref | uk_cb_version_seq | 7 | NULL |
| `text LIKE '%付款%'`（search_contract） | ref | uk_cb_version_block | 7 | Using where |

- 三条均命中复合索引，无全表扫描、无 filesort；`read_contract_blocks` 为覆盖索引（Using index）。
- `LIKE '%…%'` 前导通配无法用文本索引，但已按 `contract_version_id` 收窄到单版本（7 行）再内存过滤，无性能风险。
- 备注：存在冗余索引 `idx_cb_version_seq`（与唯一索引 `uk_cb_version_seq` 完全重复），可清理但非性能瓶颈。

## 4. 端到端与费用

- 端到端审查延迟由**真实模型主导**（DeepSeek 多轮 tool_calls），后端检索/工具路径仅占毫秒级。
- 三方案实验 DeepSeek 实际调用：**120 次 model call，费用合计 1.26 元**（`external_call` 落库，`cost_estimate_micro` 计量，含 input/output 分档单价）。
- 后端自检：`mvn -q verify` 85 tests、`uv run pytest` 73 tests 全绿。

## 5. 结论

1. **RAG 检索性能达标**：P95 25~80ms，Redis 缓存提速明显，并发 10 无退化。
2. **SQL 索引健康**：热查询均走复合索引，无全表扫描。
3. **瓶颈在真实模型**：后端对 P95 的贡献可忽略，端到端时延与费用由 DeepSeek 决定——与设计预期一致。
