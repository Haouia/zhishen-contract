# 智审合同 · 项目根目录

合同审查与知识问答系统（求职展示用途）。本仓库为**后端实施**主目录，前端为 `UI/` 静态原型（本次后端计划不实现 Streamlit）。

> **范围决策（M4-5）**：本期采用**纯后端范围**——交付 Java + Python 双服务、MySQL 数据模型、RAG 检索、Agent 编排、知识库生命周期、MCP 补查与来源监测。Streamlit 七类界面（AC-UI）与评测集编制（AC-EVAL）不在本期，**不宣称 AC-UI / AC-EVAL / 阶段⑥真实接入通过**。模拟/真实边界见 `docs/resume-evidence.md`。

- 需求与计划：`需求pro/`（需求规格说明书、后端实施展开计划 V1.0、后续实施计划 V1.0、功能模块）
- 数据库设计：`SQL/`（MySQL 8.0.26 + Flyway 迁移 + 一致性巡检）
- 既有 Python Agent 原型：`contract-review-agent/`（只加测试，阶段②复制改造复用）

## 目录布局（目标态，阶段②定型）

```
project-01/
├── SQL/ 需求pro/  UI/  contract-review-agent/   [既有·只读参照]
├── backend/            [新建] Java Spring Boot 服务（Maven）
├── python-service/     [新建] FastAPI + LangGraph + LangChain 内部服务（uv）
├── shared/contracts/   [新建] 接口契约 JSON Schema + 双向样例（F1–F4）
├── datasets/           [新建] 开发样本（8 合同 / 30 题）
├── eval/               [新建] 检索调参与评测脚本
├── docs/  scripts/     [新建] 文档与脚本
├── data/               [运行时·gitignore] Chroma / 检查点 / 导出临时
└── docker-compose.yml  [新建] MySQL 8.0.26 + Redis 7（仅本机）
```

## 阶段状态表

| 阶段 | 名称 | 状态 | 说明 |
|---|---|---|---|
| ① | 基础核查与规则 | ✅ 完成 | 治理骨架 / SQL 复验巡检 PASS / 64 测试全绿（contract-agent）/ 规则冻结 SHA-256 一致 / 8 样本 + dev-01 报告通过校验 |
| ② | 服务与持久化 | 🟡 大量实现·M1 P0 已闭环 | 双服务骨架 + 契约 v1/v2/v3（compat_check 通过）+ 状态机/执行槽；排队饿死(P0-2)已修 |
| ③ | 本地 RAG | ✅ M2 已闭环 | 检索/缓存/索引已实现；384/64 切分接入 + 真实嵌入版本记录 + 子版本索引重建 + 真实 Recall@5 评测（P0-5 已修） |
| ④ | Agent 工作台 | 🟡 大量实现·M1 P0 已闭环 | 12 工具 + 审查/问答流程已实现；离线问答(P0-1)、无候选(P0-3)、失效候选(P0-6)、导出(P0-7)、Java 复验(P0-9)已修 |
| ⑤ | 法律 MCP 与更新 | ✅ M3 已闭环 | 问答工具清单对齐 + 范围校验 + 模拟来源监测 + 补查人工核对闭环（P0-8 已修） |
| ⑥ | 真实接入与评测 | ⬜ 未启动 | P1-C 条件执行，有门禁（docs/phase6-gate.md） |
| ⑦ | 求职交付 | ⬜ 未开始 | 部署/演示/验收矩阵/证据文档待补；交付基础(P0-10)待 M4 |

> 状态口径以 `需求pro/智审合同_后续实施计划_V1.0.md`（执行基线）为准：阶段①已完成；M1 八项正确性 P0 已闭环；**M2 RAG 真实性已闭环**（P0-5 已修：384/64 长段切分 + 真实嵌入版本记录 + 子版本合同索引 + 检索评测真实 Recall@5）；**M3 问答/MCP/知识更新已闭环**（P0-8 已修：问答工具清单 + 范围校验 + 来源监测 + 补查人工核对）；剩余 P0-10（M4 交付）按里程碑继续。里程碑 M0～M5 排期与逐项修复见该文档。

## 快速开始（阶段①）

```bash
# 1. 准备环境变量（可选，默认值即可启动）
cp .env.example .env

# 2. 启动 MySQL 8.0.26 并执行迁移 + 巡检
bash scripts/dev-db-up.sh

# 3. 重置开发库（危险，仅本机）
bash scripts/dev-db-reset.sh

# 4. 旧项目测试（阶段① T1.3 补齐后）
cd contract-review-agent && uv run pytest -q
```

## 服务启动（阶段②）

```bash
# Python 内部服务（FastAPI，127.0.0.1:8100）
cd python-service && uv sync && uv run uvicorn contract_service.api.main:app --host 127.0.0.1 --port 8100

# Java 后端（Spring Boot，127.0.0.1:8080）
cd backend && mvn spring-boot:run
```

> 环境偏差：本机 3306 端口被 MySQL80 系统服务占用，`docker-compose.yml` 将 MySQL 映射到宿主 **3307**（容器内仍 3306）。干净环境若 3306 空闲可改回。
