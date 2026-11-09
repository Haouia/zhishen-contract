# 简历证据对应（resume-evidence）

> 求职展示口径：**纯后端**。本文件把「简历可写」的成果对应到可复现的证据（命令 + 结果 + 日期）。
> 原则：没有证据的不写进简历；模拟通过 ≠ 真实通过。

## 1. 范围声明（必须随简历/演示材料一并说明）

- ✅ 本计划交付：后端 Java + Python 双服务、MySQL 数据模型、RAG 检索、Agent 编排、知识库生命周期、MCP 补查、来源监测、验收矩阵。
- ❌ 不在本期：Streamlit 前端（AC-UI）、评测集编制（AC-EVAL）、真实模型/真实 MCP/官方网页抓取（P1-C，见 `docs/phase6-gate.md`）。

## 2. 可写入简历的成果 ↔ 证据

| 成果 | 证据命令 | 结果 |
|---|---|---|
| 双服务架构 + 内部契约 | `compat_check.py --version v1/v2/v3` | ✅ 三版本 PASS |
| 状态机 / 执行槽 / 排队 | `mvn -q verify`（RunQueuePromotionTest 等） | ✅ 85 tests / 0 failures |
| 事务正确性（失效候选/无候选/导出/幂等） | `mvn -q verify` | ✅ 专项通过 |
| 引用范围越权收紧 | `mvn -q verify`（ReferenceScopeTest） | ✅ 专项通过 |
| 384/64 长段切分 + bge | `uv run pytest`（test_rag.py）+ V5 迁移 | ✅ 41 passed |
| 真实嵌入版本记录 + 降级标识 | `mvn -q verify`（KnowledgeApiIntegrationTest） | ✅ 专项通过 |
| 子版本合同索引重建 | `mvn -q verify`（ChildVersionIndexTest）+ V6 迁移 | ✅ 专项通过 |
| 检索评测（自检索对账 + 真实 Recall@5） | `eval/retrieval_eval.py` | ✅ 留档 `docs/retrieval-tuning-v1.md` |
| 问答范围校验 + 补充信息关联 | `mvn -q verify`（QuestionScopeValidationTest） | ✅ 9 例通过 |
| 来源监测（模拟） | `mvn -q verify`（SourceMonitorTest） | ✅ 三路通过 |
| MCP 补查 + 人工核对闭环 | `uv run pytest`（test_mcp_mock.py）+ `mvn -q verify`（ManualReviewTest） | ✅ 通过 |
| 一致性巡检 | `dev-db-up.sh`（91_verify_data.sql） | ✅ overall=PASS |

## 3. 模拟 / 真实 边界

| 项 | 状态 | 标识 |
|---|---|---|
| 离线审查替身 | 模拟 | `offline-dummy` / `OFFLINE` 持续标识 |
| 法律 MCP 补查 | **真实（北大法宝）** | `provider=PKULAW_MCP`（模拟态 `SIMULATED` 仅在 mcp_mock 测试） |
| 来源监测 | 模拟 | `simulated=true` / `SIMULATED` |
| 检索嵌入 | 真实（bge）或降级（字符计数） | `index_degraded` / `degraded` 显式标识 |
| 真实模型 | **真实（DeepSeek）** | `deepseek-chat`，费用记录 `external_call.cost_estimate_micro` |
| 网页抓取 | 未启用 | P1-C，`docs/phase6-gate.md` 门禁（官方网页未接入） |

## 4. 验收矩阵

见 `docs/acceptance-matrix.md`（76 项 AC 的验收操作 / 预期 / 证据路径 / 命令 / 结果 / 日期）。
