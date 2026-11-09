# 架构说明（ARCHITECTURE）

> 智审合同 · 后端实施架构。状态口径以 `需求pro/智审合同_后续实施计划_V1.0.md`（执行基线）为准。

## 1. 总体结构

```
project-01/
├── backend/                Java Spring Boot 服务（127.0.0.1:8080，Maven）
│   └── 对外 REST API + 内部网关 + 业务服务 + 持久化（JdbcClient 手写 SQL）
├── python-service/         Python FastAPI + LangGraph 内部服务（127.0.0.1:8100，uv）
│   └── 文档解析/切分/嵌入/检索/Agent 编排 + MCP mock 服务
├── shared/contracts/       接口契约 JSON Schema + 双向样例（F1–F4）
├── SQL/                    MySQL 8.0.26 + Flyway 迁移 + 一致性巡检
├── datasets/               开发样本（8 合同 / 30 题 / 检索金标 / 演示夹具）
├── eval/                   检索调参评测（keyword/vector/hybrid）
├── contract-review-agent/  既有 Python 原型（阶段① 对照与回归，非运行时前提）
└── UI/                     静态原型（本次后端计划不实现 Streamlit）
```

## 2. 双服务职责边界

| 关注点 | 承担方 | 说明 |
|---|---|---|
| 业务事实源 | MySQL（Java） | contract / knowledge / agent_run / review_result / question_result / external_call 等 |
| Agent 调度 | Python（LangGraph） | 审查/问答两条图；SQLite 仅存 LangGraph 检查点 |
| 文档解析/切分 | Python | DOCX/PDF/TEXT；法规按条文、手册按条目、长段 384/64 滑窗 |
| 嵌入/检索 | Python | bge-small-zh-v1.5 + Chroma + BM25 + RRF；Redis 版本化缓存 |
| 模型调用 | Java 模型网关 | 离线替身 / 真实模型占位（真实接入归 M5） |
| 工具执行/授权/审计 | Java 工具网关 | 12+2 工具按 run_type 授权，计数上限，落库审计 |
| 外部 MCP 补查 | Java | 真实 MCP 协议（Streamable HTTP）指向本地 mcp_mock |

## 3. 存储职责（单事实源）

| 存储 | 用途 | 可否重建 | 是否业务事实 |
|---|---|---|---|
| MySQL | 唯一业务事实源 | 否 | ✅ |
| Chroma（data/chroma） | 向量派生索引 | 可重建 | ❌ |
| BM25（data/bm25） | 关键词派生索引 | 可重建 | ❌ |
| Redis | 检索结果缓存（1h TTL） | 可重建 | ❌ |
| SQLite（data/checkpoints） | LangGraph 检查点 | 可重建 | ❌ |

**原则**：先落库后恢复图（决定落 MySQL 事务成功后才 resume 图）；派生索引失败不阻断业务，显式降级并标识。

## 4. 内部契约（Java ↔ Python）

| 契约 | 端点 | 方向 | 说明 |
|---|---|---|---|
| F1 | `/internal/parse` `/internal/export-docx` `/internal/validate-review` `/internal/agent/*` `/internal/health` | Java → Python | 解析/导出/校验/Agent |
| F2 | `/internal/retrieve` `/internal/kb/build|validate` `/internal/contract/build` | Java → Python | 检索与索引 |
| F3 | `/internal/gateway/*`（模型/工具/上下文/apply-decision） | Python → Java | 模型/工具/上下文反向调用 |
| F4 | 法律 MCP 工具名映射 | Java → mcp_mock | search_legal_references / get_legal_reference |

- 双向鉴权：`INTERNAL_TOKEN`（两侧同源，`scripts/dev-up.sh` 导出默认 dev 令牌；非 dev 环境 `InternalTokenStartupGuard` 强制显式配置）。
- 错误契约统一 `{"code","message","details"}`，与 Java `ApiError` 对齐。
- 无自动重试（`retries=0`）；发送结果不明转 `UNCERTAIN`/`PENDING`，人工核对闭环。

## 5. 关键流程

1. **审查流程**：导入合同 → 确认（正文/主体）→ 创建审查运行 → LangGraph（读块→检索→五项→submit_review）→ Java 双闸门落库 → interrupt 挂起（AWAITING_APPROVAL）→ 人工决定 → 子版本 + 索引重建 → COMPLETED。
2. **问答流程**：创建问答运行（范围校验）→ LangGraph（retrieve_knowledge / search_contract_history → submit_answer）→ 引用定位复验落库。
3. **知识更新**：来源登记 → 快照导入（切分草案）→ 核验 → 发布 → 构建/验证/激活；来源监测（模拟）变化 → 待核验快照（不自动发布）。
4. **补查链**：本地不足 → 法律 MCP（搜索≤2/获取≤3）→ 失败降级不阻塞本地问答；发送不明 → PENDING → 人工核对三结论。

## 6. 设计决策

- **单事实源**：业务只写 MySQL；派生索引可重建。
- **先落库后恢复图**：决定/结果先 MySQL 事务提交，再 resume LangGraph（幂等）。
- **无自动重试**：模型/MCP 调用保持 retries=0；发送不明转 PENDING。
- **模拟与真实分离**：离线替身、模拟 MCP、模拟来源监测持续标识；真实接入单列 M5（`docs/phase6-gate.md`）。
- **契约兼容**：新增字段/错误码先升级 `shared/contracts/vN`，双侧测试通过后再改实现。
