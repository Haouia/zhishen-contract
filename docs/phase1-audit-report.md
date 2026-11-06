# 阶段① 基础核查报告（phase1-audit-report）

整理日期：2026年11月04日。对 `contract-review-agent/contract_agent/` 7 个 Python 文件与 SQL 资产逐项核查，给出「可复用 / 需改造 / 已修复」结论。

## 1. 环境与工具链核查

| 项 | 计划要求 | 本机实测 | 结论 |
|---|---|---|---|
| Python | 3.12 | 3.12.10 | ✅ |
| Java | 21 | 21.0.8 | ✅ |
| Maven | — | 3.9.14 | ✅ |
| uv | — | 0.12.15 | ✅ |
| Docker | — | 29.8.2 | ✅ |
| MySQL 客户端 | — | 8.0.26 | ✅ |

> 环境偏差：本机 3306 端口被 `MySQL80` 系统服务占用，`docker-compose.yml` 将 MySQL 容器映射到宿主 **3307**（容器内仍 3306）。

## 2. SQL 资产核查

| 资产 | 结论 |
|---|---|
| `00_create_database.sql` + V1/V2/V3 迁移 | ✅ 干净实例重放成功 |
| `tools/91_verify_data.sql` 巡检 | ✅ `overall=PASS, total_violations=0`（38 项检查全 0） |
| 40 表 + 10 触发器 + 7 视图 | ✅ 与 README 描述一致 |
| 触发器与需求一致性 | 详见 `docs/sql-invariants.md` |

## 3. 旧项目逐文件结论

### 3.1 `schema.py` — **可复用**
- 校验核心：`Document`/`Block`/`Review`/`Finding`/`Revision` Pydantic 模型 + `validate_review`（五项各一次、全文覆盖前置、子串证据、待确认占位、sha256 绑定）。
- 阶段②处理：原样复制到 `python-service/contract_agent/`。
- 测试：已补 `test_schema.py`（17 项）。

### 3.2 `documents.py` — **可复用**
- 解析（txt/docx/pdf）与导出：10MiB/30 页/20000 字符边界、zip 炸弹、加密/扫描/修订拒绝、块 ID 稳定性。
- 阶段②处理：原样复用，仅新增 `normalize:"strict"` 模式（阶段④导出比对用）。
- 测试：已补 `test_documents.py`（17 项）。

### 3.3 `tools.py` — **需改造**
- 现状：4 个审查工具（read/search/rules/submit_review）+ `execute_tool` 本地执行，直连 `doc`。
- 阶段②处理：改造为经 `gateway_client.py` 调用 Java 网关（`/internal/gateway/tools/execute`）；Python 只保留参数 Schema 与转发。
- 测试：已补 `test_tools.py`（9 项）。

### 3.4 `agent.py` — **需改造**
- 现状：LangGraph 四节点图（model/tools/approval/apply），`model_node` 直连本地 model，`tools_node` 本地 `execute_tool`。
- 阶段②处理：`model_node` 改调 Java 网关（模型单次调用）；`tools_node` 改网关转发；保留 interrupt/resume 骨架。
- 测试：已补 `test_agent.py`（5 项）。

### 3.5 `store.py` — **需改造（阶段②弃用，逻辑移植 Java）**
- 现状：SQLite 直存（documents/runs/versions/calls/events），含预算预留、`(run_id, step)` 去重、DONE 复用、UNCERTAIN 拒绝、approve 幂等。
- 阶段②处理：SQLite 仅保留 LangGraph 检查点；预算/幂等/状态机逻辑移植到 Java `BudgetService`/`IdempotencyService`/`RunCoordinator`。
- 测试：已补 `test_store.py`（16 项），作为移植语义的参照基准。

### 3.6 `model.py` — **需改造**
- 现状：`DeepSeek`（httpx 直连，禁重试 + 预算预留）+ `OfflineModel`（确定性四步脚本）。
- 阶段②处理：`OfflineModel` 移植为 Java `OfflineDummyResponder`（三模式复用 + 服务端绑定）；真实模型改走 Spring AI 单次调用。
- 测试：由 `test_agent.py` 通过 `OfflineModel` 覆盖。

### 3.7 `rules.json` — **可复用**
- 五项规则 `service-provider-v1`，规范化 SHA-256 与 V2 种子一致（详见 `docs/rule-freeze-v1.md`）。

## 4. 测试补齐汇总

| 测试文件 | 覆盖点 | 用例数 |
|---|---|---|
| `test_documents.py` | 三格式、边界、恶意样本、块 ID 稳定、导出回读 | 17 |
| `test_schema.py` | 五项各一次、全文覆盖、子串证据、占位、sha256 绑定 | 17 |
| `test_tools.py` | seen 累加、规则过滤、未知工具、submit 校验 | 9 |
| `test_agent.py` | 全流程、interrupt/恢复、幂等、8 轮/16 次上限 | 5 |
| `test_store.py` | 去重、DONE 复用、UNCERTAIN 拒绝、预算、approve 幂等 | 16 |
| **合计** | | **64** |

运行结果：`cd contract-review-agent && uv run pytest -q` → **64 passed**（2026-11-06 复验）。

## 5. 阶段①剩余项

- [x] T1.1 治理骨架（README/.gitignore/docker-compose/scripts）
- [x] T1.2 干净实例重放 + 巡检 PASS（触发器逐条核对见 `docs/sql-invariants.md`）
- [x] T1.3 测试补齐（61 passed）
- [x] T1.4 规则冻结（SHA-256 校验一致）
- [x] T1.5 开发样本（8 合同 + 替身报告 + bindings + 30 题；dev-01 报告通过 validate_review，证据为真实子串，正文 SHA-256 `8e425ad8…` 与 bindings/meta 一致）
