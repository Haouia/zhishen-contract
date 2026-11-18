# 部署与启动（DEPLOYMENT）

> 两种运行形态：**本机开发**（Windows / Git Bash，dev profile）与**容器化部署**（Linux 服务器，
> prod profile，nginx 绑定宿主回环）。见 §3 与 §7。

## 1. 前置依赖

| 依赖 | 版本 | 说明 |
|---|---|---|
| JDK | 21 | 编译运行 Java 服务（本机开发） |
| Maven | 3.9+ | 打包 backend（本机开发） |
| Docker Desktop / Engine | 24+（含 compose v2） | MySQL/Redis；容器化部署全部服务 |
| uv | 0.x | Python 服务依赖与运行（本机开发） |

## 2. 环境变量

复制 `.env.example` 为 `.env`（已 gitignore），按需修改：

| 变量 | 默认 | 说明 |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `dev` | 本机开发用 dev；容器内由 compose 固定 prod |
| `MYSQL_ROOT_PASSWORD` | `contract_review_dev` | MySQL root 口令 |
| `MYSQL_PORT` | `3307` | 宿主 MySQL 端口（本机 3306 被系统 MySQL80 占用） |
| `DB_USER` / `DB_PASSWORD` | `root` / `contract_review_dev` | 业务账号（容器内默认 `contract_review`） |
| `REDIS_PORT` / `REDIS_URL` | `6379` | 宿主端口 / Python 连接串 |
| `INTERNAL_TOKEN` | `dev-internal-token` | Java↔Python 内部令牌（**非 dev 环境必须显式配置，否则启动被拒**） |
| `PYTHON_SERVICE_URL` / `JAVA_GATEWAY_URL` | 回环地址 | 两侧互调地址（容器内由 compose 覆盖） |
| `DEEPSEEK_*` | 空/官方默认 | 真实模型凭证与单价（留空走离线替身） |
| `MCP_*` | 模拟服务 | 法律 MCP 地址/令牌/白名单 |
| `OFFICIAL_WEB_ENABLED` | `false` | 官方网页补查开关（仅登记域名） |
| `SOURCE_MONITOR_ENABLED` | `false` | 来源监测（模拟）开关 |
| `INSTALL_RAG` | `true` | Python 镜像是否安装 rag 组（2核2G 设 false） |
| `NGINX_HTTP_PORT` | `80` | nginx 宿主回环端口，80 被占用时可设为 8088 |
| `JAVA_TOOL_OPTIONS` | `-Xmx768m` | JVM 内存（4核8G 建议 `-Xmx1536m`） |

在线审查的逐条法律资料需要同时更新 Java、Python 和 `UI/`，数据库由 Flyway 执行 `V10`。用真实服务时在部署环境设置 `MCP_ENABLED=true`、`MCP_BASE_URL`、`MCP_ENDPOINT` 和 `MCP_TOKEN`。使用已启用的 DeepSeek 在线模型新建审查后，Java 按固定议题词检索，同一任务每个议题检索一次，最多 16 次。

## 3. 本机启动步骤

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

# Java 后端（默认 profile=prod；本机调试必须显式 dev，否则缺 INTERNAL_TOKEN 会拒绝启动）
cd backend && SPRING_PROFILES_ACTIVE=dev mvn spring-boot:run

# 模拟法律 MCP（补查演示，可选）
cd python-service && uv run python mcp_mock/server.py
```

## 5. 测试与验收命令

```bash
cd backend && mvn -q verify                          # Testcontainers 需 Docker
cd python-service && uv run pytest -q
cd python-service && uv run python ../shared/compat_check.py --version v1  # 及 v2/v3
cd eval && uv run python retrieval_eval.py --set dev --methods keyword,vector,hybrid
bash scripts/test-redis-fallback.sh                   # Redis 回退
```

## 6. 环境偏差

- 本机 3306 被 MySQL80 系统服务占用，docker MySQL 映射到宿主 **3307**（容器内仍 3306）。干净环境 3306 空闲可改回。
- Docker Desktop 不会常驻：跑 `mvn verify`（Testcontainers）前须确认 `docker info` 可用。

## 7. 容器化部署（Linux 服务器）

拓扑：`浏览器 → nginx:80 → java:8080 → python:8100 / mysql:3306 / redis:6379`。
Nginx、MySQL 和 Redis 的宿主端口都绑定 `127.0.0.1`。Java 与 Python 通过容器网络访问。

### 7.1 首次部署

```bash
git clone <repo> && cd project-01

# 1) 密钥（替换所有占位，禁止使用示例值）
cp .env.example .env
sed -i "s/^INTERNAL_TOKEN=.*/INTERNAL_TOKEN=$(openssl rand -hex 32)/" .env
# 同时修改 MYSQL_ROOT_PASSWORD / DB_PASSWORD，并填入 DEEPSEEK_API_KEY（如需真实模型）
chmod 600 .env

# 2) 构建并启动（首次需拉取基础镜像）
docker compose up -d --build

# 3) 验证
docker compose ps                       # java/python/mysql/redis 均 healthy
curl -fsS http://127.0.0.1/            # UI 静态页
curl -fsS http://127.0.0.1/api/knowledge/versions   # 经 nginx 反代到 Java
curl -o /dev/null -w '%{http_code}\n' http://127.0.0.1/internal/health   # 期望 403
curl -o /dev/null -w '%{http_code}\n' http://127.0.0.1/actuator/health   # 期望 404
```

> 本机 80 已被其它服务占用时：`NGINX_HTTP_PORT=8088 docker compose up -d`，以下地址相应换成 `:8088`。

### 7.2 数据库迁移

- 容器内 Java 以 prod profile 启动，Flyway `baseline-on-migrate=false`。全新空库执行 V1–V10。
- `SQL/` 是唯一权威源，`./SQL/migrations` 只读挂载到容器 `/app/migrations`；新增迁移后重启 java 即生效，无需重建镜像。
- 已有 dev 库升级前先备份；Flyway 只执行 `flyway_schema_history` 中未出现的版本。
- 升级时替换原 Java 容器。V9 将遗留的 `BUILDING` 标记为可重试的 `FAILED`，并补齐草稿或失败版本缺失的已发布快照成员。已封存版本中的遗留快照可通过选入新草稿重新构建。
- 按当前单 Java 实例部署，服务启动时会将上一次中断的 `BUILDING` 转为 `FAILED`，可在知识库页面重试构建。

### 7.3 资源建议

| 规格 | `INSTALL_RAG` | `JAVA_TOOL_OPTIONS` | 说明 |
|---|---|---|---|
| 2核4G | `true` | `-Xms256m -Xmx768m -XX:MaxMetaspaceSize=256m` | 推荐演示配置（真实 bge 检索） |
| 4核8G | `true` | `-Xms512m -Xmx1536m -XX:MaxMetaspaceSize=384m` | 并发更宽松 |
| 2核2G | `false` | `-Xms192m -Xmx512m` | 可用但紧张；检索降级并如实标识 |

其余限额见 `docker-compose.yml`：mysql `1g`、python `1g`、java `1536m`、redis `256m`、nginx `128m`。

### 7.4 日志

- Java：stdout（`docker logs contract-review-java`）+ `/app/logs/backend.log`（滚动 20MB×7 天，卷 `backend-logs`）。
- Python：stdout + `/app/logs/python.log`（`uvicorn-logging.json`，滚动 10MB×3，卷 `python-logs`）。

### 7.5 密钥轮换

| 密钥 | 轮换步骤 |
|---|---|
| `INTERNAL_TOKEN` | 改 `.env` → `docker compose up -d java python`（两侧必须同源，否则 Python→Java 401） |
| `MYSQL_ROOT_PASSWORD` / `DB_PASSWORD` | 先 `ALTER USER` 改库内口令，再更新 `.env` 并重启 java |
| `DEEPSEEK_API_KEY` / `MCP_TOKEN` | 改 `.env` → `docker compose up -d java`（密钥只进环境变量，不落镜像） |

### 7.6 安全边界

- 业务 API 面向本机演示。远程访问需由部署方在回环入口前配置带 TLS 和访问控制的反向代理。
- `/internal/*` 由 nginx 直接 403；`/actuator/*` 返回 404。
- 缺少 `INTERNAL_TOKEN` 时 `InternalTokenStartupGuard` 在**绑定端口前**抛错，容器退出（`docker compose logs java` 可见原因）。
- Java/Python 镜像以非 root（uid 10001）运行；`.env` 权限 600。

## 8. 已知限制

- 纯后端 + 静态 UI：无独立前端构建（UI 为无依赖静态页，nginx 直接托管）。
- 官方网页抓取依赖政务站可访问性；Linux 容器需系统 CA，若遇 PKIX 失败需在镜像内补 CA 或关闭该功能。
- bge 模型首次加载需联网下载，离线时 Embedder 降级为字符计数嵌入（`index_degraded=1`）。
