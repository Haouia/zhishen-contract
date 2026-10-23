# 运行环境事实（2026-10-22 Lead 实测确认）

> 供所有流参考。与 docs/recon-architecture-report.md 互补；以本文件的实测结论为准。

## MySQL 实例身份（已实测）

| 项 | 值 |
|---|---|
| 业务实例端口 | 127.0.0.1:13316 |
| 数据目录 | `C:\Users\legion\Desktop\project-01\.runtime-v6\mysql\`（在仓库目录之外！位于 project-01 层） |
| server_uuid | `509958e0-c777-11f1-bf17-00ff8f7e4ddb` |
| 数据库 | `zhishen_demo`（业务演示基线）、`zhishen_test`（测试库） |
| 应用账号 | user=`zhishen`（密码见 .runtime/local-env.ps1，不得外泄） |
| 当前状态 | 已由 Lead 用 `mysqld --no-defaults --basedir="C:\Program Files\MySQL\MySQL Server 8.0" --datadir=...\.runtime-v6\mysql --bind-address=127.0.0.1 --port=13316 --mysqlx=0 --tls-version=TLSv1.2,TLSv1.3 --skip-log-bin --console` 启动（后台任务 pwsh-4f39471973c44117） |

基线抽样（zhishen_demo）：Flyway=19；users=3；contracts=5；versions=6；reports=5；model_cost_ledger=0；model_bill_records=0；contract_ai_analyses=0；review_requests=2。历史模型开发流水（7 次真实调用等）可能记录在 zhishen_test 或独立日志中，P0-4 需核对两库。

## 关键纠正与坑

1. **`start-local-mysql.ps1` 的数据目录解析是对的**：`Split-Path (Split-Path $PSScriptRoot -Parent) -Parent` 得到 `C:\Users\legion\Desktop\project-01`，再拼 `.runtime-v6/mysql`。它故意指向仓库外的 project-01 层。不要把仓库内的 `.runtime\mysql` 当成业务库！
2. 仓库内 `.runtime\mysql` 是**另一个旧空实例**（server_uuid `175cfc7f-c777-11f1-80e1-00ff8f7e4ddb`，只有系统库，无业务表）——可改作**专用测试实例**数据目录（如 13317），但使用前须先核对身份。
3. **PowerShell 执行策略禁止直接运行 .ps1**（实测 `.\scripts\start-local-mysql.ps1` 报 UnauthorizedAccess）。运行脚本先执行 `Set-ExecutionPolicy -Scope Process Bypass -Force`（当前进程内有效，无需管理员），或 `pwsh -ExecutionPolicy Bypass -File <script>`。统一启动入口必须处理这一点（如提供 .cmd 包装）。
4. 僵尸进程：mysqld PID 6008（服务会话、无监听、0 CPU）是历史残留，勿杀勿用；系统 MySQL80 服务（PID 7068）监听 3306/33060，与项目无关，**不要动它**。
5. 测试清理入口危害（recon 已定位）：`tests/browser-smoke.cjs:13`、`tests/browser-model.cjs:14`、`tests/recovery-drill.cjs:12`、`tests/model-recovery.cjs:5,51`、`tests/recovery-quarantine.cjs:6,61`、`tests/health-failure.cjs:5,9`、`tests/pilot-capacity.cjs:5,14`、`tests/assistant-runtime.cjs:6`（13316|13317）、Java `AiAssistantMysqlTest.java:34`、`PilotModelApprovalMysqlTest.java:41` 等仍允许 13316/zhishen_test 并 DELETE 全部表（含 model_cost_ledger/model_bill_records）。P0-2 必须修。
6. 新静态文件需加入 `LocalSecurityFilter` 白名单（约 line 59）；prompts/*.txt 变更会改变审批配置哈希，只能新增文件、不能改旧文件。
7. `review_requests(version_id,task_kind)` 与 `reports.version_id` 有 UNIQUE 约束（一版本一分析假设），V20+ 需按计划放宽。
