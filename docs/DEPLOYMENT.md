# 部署与启动（DEPLOYMENT）

> 本机单用户开发环境（Windows / Git Bash）。生产部署不在本计划范围（无公网、无真实密钥）。

## 1. 前置依赖

| 依赖 | 版本 | 说明 |
|---|---|---|
| JDK | 21 | 编译运行 Java 服务 |
| Maven | 3.9+ | 打包 backend |
| Docker Desktop | 任意 | MySQL 8.0.26 + Redis 7（docker compose） |
| uv | 0.x | Python 服务依赖与运行 |

## 2. 环境变量

复制 `.env.example` 为 `.env`（已 gitignore），按需修改：

| 变量 | 默认 | 说明 |
|---|---|---|
| `MYSQL_ROOT_PASSWORD` | `contract_review_dev` | 本地开发库密码 |
| `MYSQL_PORT` | `3307` | 宿主 MySQL 端口（本机 3306 被系统 MySQL80 占用） |
| `REDIS_PORT` | `6379` | Redis 端口 |
| `INTERNAL_TOKEN` | `dev-internal-token` | Java↔Python 内部令牌（非 dev 环境必须显式配置） |
| `PYTHON_SERVICE_URL` | `http://127.0.0.1:8100` | Python 服务地址 |
| `SOURCE_MONITOR_ENABLED` | `false` | 来源监测（模拟）开关 |

## 3. 启动步骤

```bash
# 1) 初始化数据库（迁移 V1~V4 + 一致性巡检）
bash scripts/dev-db-up.sh

# 2) 一键启动 MySQL + Redis + Java + Python（含 rag 可选组安装）
bash scripts/dev-up.sh
```

`dev-up.sh` 会：启动 docker compose（mysql/redis）→ 等 MySQL 就绪 → 检查 `agent_run` 表 → `uv sync --extra rag` → 后台启动 Python(8100) + Java(8080) → 健康检查。

## 4. 单独启动（开发调试）

```bash
# Python 内部服务
cd python-service && uv sync --extra rag && uv run uvicorn contract_service.api.main:app --host 127.0.0.1 --port 8100

# Java 后端
cd backend && mvn spring-boot:run

# 模拟法律 MCP（补查演示，可选）
cd python-service && uv run python mcp_mock/server.py
```

## 5. 测试与验收命令

```bash
cd backend && mvn -q verify                          # 85 tests（Testcontainers，需 Docker）
cd python-service && uv run pytest -q                # 41 passed
cd python-service && uv run python ../shared/compat_check.py --version v1  # 及 v2/v3
cd eval && uv run python retrieval_eval.py --set dev --methods keyword,vector,hybrid
bash scripts/test-redis-fallback.sh                   # Redis 回退
```

## 6. 环境偏差

- 本机 3306 被 MySQL80 系统服务占用，docker MySQL 映射到宿主 **3307**（容器内仍 3306）。干净环境 3306 空闲可改回。
- Docker Desktop 不会常驻：跑 `mvn verify`（Testcontainers）前须确认 `docker info` 可用。

## 7. 已知限制

- 纯后端范围：Streamlit 前端不在本期（见 README 范围声明）。
- 真实模型 / 真实 MCP / 官方网页抓取未启用（P1-C，`docs/phase6-gate.md` 门禁）。
- bge 模型首次加载需联网下载，离线时 Embedder 降级为字符计数嵌入（`index_degraded=1`）。
