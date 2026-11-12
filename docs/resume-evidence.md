# 简历证据对应（resume-evidence）

> 求职展示口径：**纯后端**。本文件把「简历可写」的成果对应到可复现的证据（命令 + 结果 + 日期）。
> 原则：没有证据的不写进简历；模拟通过 ≠ 真实通过。

## 1. 范围声明（必须随简历/演示材料一并说明）

- ✅ 本计划交付：后端 Java + Python 双服务、MySQL 数据模型、RAG 检索、Agent 编排、知识库生命周期、MCP 补查、来源监测、验收矩阵、**真实模型（DeepSeek）/ 真实 MCP（北大法宝）/ 官方网页补查（直接抓取）接入与评测（阶段⑥ M5）**。
- ❌ 不在本期：Streamlit 前端（AC-UI）、评测集编制（AC-EVAL，已由用户自编冻结 `datasets/eval`）。

## 2. 可写入简历的成果 ↔ 证据

| 成果 | 证据命令 | 结果 |
|---|---|---|
| 双服务架构 + 内部契约 | `compat_check.py --version v1/v2/v3` | ✅ 三版本 PASS |
| 状态机 / 执行槽 / 排队 | `mvn -q verify`（RunQueuePromotionTest 等） | ✅ 85 tests / 0 failures |
| 事务正确性（失效候选/无候选/导出/幂等） | `mvn -q verify` | ✅ 专项通过 |
| 引用范围越权收紧 | `mvn -q verify`（ReferenceScopeTest） | ✅ 专项通过 |
| 384/64 长段切分 + bge | `uv run pytest`（test_rag.py）+ V5 迁移 | ✅ 73 passed（含新增 Agent/文档专项） |
| 真实嵌入版本记录 + 降级标识 | `mvn -q verify`（KnowledgeApiIntegrationTest） | ✅ 专项通过 |
| 子版本合同索引重建 | `mvn -q verify`（ChildVersionIndexTest）+ V6 迁移 | ✅ 专项通过 |
| 检索评测（自检索对账 + 真实 Recall@5） | `eval/retrieval_eval.py` | ✅ 留档 `docs/retrieval-tuning-v1.md` |
| 问答范围校验 + 补充信息关联 | `mvn -q verify`（QuestionScopeValidationTest） | ✅ 9 例通过 |
| 来源监测（模拟） | `mvn -q verify`（SourceMonitorTest） | ✅ 三路通过 |
| MCP 补查 + 人工核对闭环 | `uv run pytest`（test_mcp_mock.py）+ `mvn -q verify`（ManualReviewTest） | ✅ 通过 |
| 一致性巡检 | `dev-db-up.sh`（91_verify_data.sql） | ✅ overall=PASS |
| 真实 DeepSeek 模型接入 + 评测 | `eval/run_review_experiment.py`（12 合同 × 5 维度） | ✅ 召回 100%、准确率 33.3%，留档 `docs/deepseek-eval-v1.md` |
| 真实北大法宝 MCP 补查评测 | `eval/mcp_supplement_eval.py` | ✅ 5 维度 44 条现行有效法源，留档 `docs/deepseek-mcp-eval-v1.md` |
| 官方网页补查（直接抓取 + 域名白名单） | `scripts/e2e-official-web.sh` | ✅ 抓正文 3624 字符 + 未登记域名越权拒绝 + 落库，`OfficialWebGatewayService` |
| 性能实验（P95/并发/EXPLAIN） | `eval/perf_test.py` | ✅ 检索 P95 25ms、并发 10 无退化、索引健康，留档 `docs/perf-eval-v1.md` |

## 3. 模拟 / 真实 边界

| 项 | 状态 | 标识 |
|---|---|---|
| 离线审查替身 | 模拟 | `offline-dummy` / `OFFLINE` 持续标识 |
| 法律 MCP 补查 | **真实（北大法宝）** | `provider=PKULAW_MCP`（模拟态 `SIMULATED` 仅在 mcp_mock 测试） |
| 来源监测 | 模拟 | `simulated=true` / `SIMULATED` |
| 检索嵌入 | 真实（bge）或降级（字符计数） | `index_degraded` / `degraded` 显式标识 |
| 真实模型 | **真实（DeepSeek）** | `deepseek-chat`，费用记录 `external_call.cost_estimate_micro` |
| 网页抓取 | **真实（直接抓取）** | `provider=OFFICIAL_WEB`，只访问登记白名单域名（FR-EXT-010），临时资料标 `unverified` |

## 4. 验收矩阵

见 `docs/acceptance-matrix.md`（76 项 AC 的验收操作 / 预期 / 证据路径 / 命令 / 结果 / 日期）。
