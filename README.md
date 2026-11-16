# 智审合同 · 项目根目录

合同审查与知识问答系统（求职展示用途）。本仓库为**后端实施**主目录，前端为 `UI/` 静态原型（本次后端计划不实现 Streamlit）。

> **范围决策（M4-5）**：本期采用**纯后端范围**——交付 Java + Python 双服务、MySQL 数据模型、RAG 检索、Agent 编排、知识库生命周期、MCP 补查与来源监测。Streamlit 七类界面（AC-UI）与评测集编制（AC-EVAL）不在本期，**不宣称 AC-UI / AC-EVAL**；阶段⑥真实模型（DeepSeek）、真实 MCP（北大法宝）与官方网页补查（直接抓取）接入及评测已完成。模拟/真实边界见 `docs/resume-evidence.md`。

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
| ② | 服务与持久化 | ✅ 完成 | 双服务骨架 + 契约 v1/v2/v3（compat_check 通过）+ 状态机/执行槽 + 排队提升 |
| ③ | 本地 RAG | ✅ 完成 | 检索/缓存/索引 + 384/64 切分 + 真实嵌入版本记录 + 子版本索引重建 + 真实 Recall@5 评测 |
| ④ | Agent 工作台 | ✅ 完成 | 12+2 工具 + 审查/问答流程 + 离线问答/无候选/失效候选/导出/Java 复验闭环 |
| ⑤ | 法律 MCP 与更新 | ✅ 完成 | 问答工具清单对齐 + 范围校验 + 模拟来源监测 + 补查人工核对闭环 |
| ⑥ | 真实接入与评测 | ✅ 完成 | DeepSeek + 北大法宝 MCP + 官方网页直接抓取，三方案对比 + 性能实验 |
| ⑦ | 求职交付 | ✅ 完成 | 部署/演示/验收矩阵/证据文档齐全（P0-10 已补），里程碑标签 m1~m5 |

> 状态口径以 `需求pro/智审合同_后续实施计划_V1.0.md`（执行基线）为准：阶段①～⑦ 全部完成，**P0 全 10 项清零**。阶段⑥真实接入（DeepSeek + 北大法宝 MCP + 官方网页直接抓取）三方案对比与性能实验已完成。里程碑标签 `m1-correctness`/`m2-rag`/`m3-qa-mcp`/`m4-delivery`/`m5-real-integration`。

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
# 一键启动 MySQL + Redis + Java + Python（含 rag 可选组）
bash scripts/dev-up.sh
```

单独启动：

```bash
# Python 内部服务（FastAPI，127.0.0.1:8100）
cd python-service && uv sync --extra rag && uv run uvicorn contract_service.api.main:app --host 127.0.0.1 --port 8100

# Java 后端（Spring Boot，127.0.0.1:8080）；默认 profile=prod，本机必须显式 dev
cd backend && SPRING_PROFILES_ACTIVE=dev mvn spring-boot:run
```

## 测试与验收

```bash
cd backend && mvn -q verify                          # Testcontainers 需 Docker
cd python-service && uv run pytest -q
cd python-service && uv run python ../shared/compat_check.py --version v1   # 及 v2/v3
cd eval && uv run python retrieval_eval.py --set dev --methods keyword,vector,hybrid
bash scripts/clean-env-check.sh                       # 干净环境检查
```

## 演示（全程 OFFLINE / SIMULATED，无真实密钥/合同/公网）

```bash
bash scripts/demo-flow-1.sh    # 合同审查（离线替身，五项 + 修改候选）
bash scripts/demo-flow-2.sh    # 合同问答（ANSWERED 带引用 / INSUFFICIENT）
bash scripts/demo-flow-3.sh    # 知识更新（登记→导入→核验→建版本→构建→激活→检索）
```

指定其他测试实例时，可在运行演示脚本前设置 `JAVA_URL` 为服务入口。

## 服务器部署（Docker Compose，nginx 绑定宿主回环）

```bash
cp .env.example .env
# 必须替换：INTERNAL_TOKEN / MYSQL_ROOT_PASSWORD / DB_PASSWORD（可选 DEEPSEEK_API_KEY）
chmod 600 .env
docker compose up -d --build

curl -fsS http://127.0.0.1/          # UI
curl -fsS http://127.0.0.1/api/knowledge/versions   # 经 nginx 反代到 Java
```

拓扑为 `nginx:80 → java:8080 → python:8100 / mysql:3306 / redis:6379`。工作台通过宿主回环访问。
`/internal/*` 在 nginx 返回 403，`/actuator/*` 返回 404。缺少 `INTERNAL_TOKEN` 时 Java 在绑定端口前拒绝启动。
资源建议（2核4G：`INSTALL_RAG=true` + `-Xmx768m`）、密钥轮换与迁移说明见 [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) §7。

## 已知限制 / 未验证项

- **纯后端范围**：Streamlit 前端（AC-UI）与评测集编制（AC-EVAL）不在本期，不宣称通过。
- **官方网页直接抓取（best-effort）**：只访问登记白名单域名（FR-EXT-010）；搜索腿受政务站 JS 渲染限制，正文抓取腿可用（需 `-Djavax.net.ssl.trustStoreType=Windows-ROOT` 信任政务站国产 CA）。来源监测定期检查仍为模拟。
- **模拟与真实分离**：离线替身、模拟 MCP、模拟来源监测均持续标识（`OFFLINE`/`SIMULATED`）；检索嵌入在 bge 未安装时降级为字符计数（`index_degraded=1`），不冒充真实索引。
- 完整 AC 验收矩阵见 `docs/acceptance-matrix.md`；简历证据对应见 `docs/resume-evidence.md`。

> 环境偏差：本机 3306 端口被 MySQL80 系统服务占用，`docker-compose.yml` 将 MySQL 映射到宿主 **3307**（容器内仍 3306）。干净环境若 3306 空闲可改回。
