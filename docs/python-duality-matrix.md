# Python 双包差异矩阵

项目同时存在两份 Python 实现，职责不同，**不合并**：

- `contract-review-agent/contract_agent/`：阶段①独立原型，只读冻结，自带 SQLite 工作区与直连模型；
- `python-service/contract_service/`：阶段②起的内部服务，业务事实在 Java MySQL，模型/工具经 Java 网关。

## 差异矩阵

| 维度 | contract-review-agent（旧原型） | python-service（现行服务） |
| --- | --- | --- |
| 状态 | 阶段①冻结，仅修复明确缺陷 | 持续演进（阶段②+） |
| 业务事实 | SQLite `workspace.sqlite` | Java MySQL（唯一事实源） |
| 模型调用 | `model.py` 直连供应商 | `gateway_client.model_call` → Java 模型网关 |
| 工具执行 | 本地 `tools.execute_tool` | `gateway_client.tool_execute` → Java 工具网关（授权/计数/审计） |
| 人工确认 | `store.approve` 原地生成版本 | LangGraph `interrupt` + Java `apply-decision` 幂等落库 |
| 检索 | 无 | `rag/`（Chroma + BM25 + RRF + Redis 缓存），`/internal/retrieve` |
| HTTP 入口 | 无（脚本/Streamlit 时代遗留） | FastAPI `/internal/*`（`api/main.py`） |
| 图编排 | 单审查流程 | 审查（review）+ 问答（question）双流程 |
| 校验范围 | Review 结构/证据/修订 | Review + Answer 结构；修订复验双端一致 |
| 修改操作 | replace / insert_before / insert_after | replace / insert_before / insert_after |
| 依赖 | langgraph、python-docx、pypdf | FastAPI、LangGraph、httpx、redis、mcp、python-docx、pypdf |
| 测试 | `tests/`（64 项） | `tests/`（28 项，含 RAG/MCP mock） |

## 共享冻结物

`rules.json` 两份内容逐字节一致，SHA-256 冻结为：

```text
b8ad2e7c9fbf6e4327a2f86ef5b334cadac1e91a5e92c2d50313339072234864
```

`python-service/tests/test_rules_freeze.py` 同时校验两份文件，任一文件漂移即失败。
修改规则必须同步两份并显式更新冻结值。

## 边界

- 旧原型仅用于阶段①对照与回归，不接入 MySQL、不承载新功能。
- 新服务的 `documents.py`/`schema.py` 与旧原型同名但契约已扩展（如 Answer、degraded），
  不要跨包导入。
