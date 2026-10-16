# 智审合同 V6 · Java / Spring Boot / MySQL

**新主线，不再以 Python + SQLite 提供网站后端。** 前端继续使用 HTML/CSS/JavaScript，无需 Node 构建即可运行。Python 仅是可选的 HTTP 接口调用客户端。

这是包含登录、工作台、合同版本、模拟/模型辅助报告、人工复核、项目、模板、消息、成员管理的小网站。它是**本机虚构数据演示版**，不是可直接公网部署的法律审查服务。

## 1. 技术选型

| 层次 | 本版实际实现 |
|---|---|
| 后端 | Java 21、Spring Boot 3.5.0、Spring MVC |
| 数据访问 | Spring JDBC / JdbcTemplate、HikariCP、事务及行锁 |
| 数据库 | MySQL、InnoDB、utf8mb4；Flyway V1–V9：原有业务表、金额账本及按版本私有保存的 DOCX 原件 |
| 前端 | HTML/CSS/JavaScript，由 Spring Boot 同源托管 |
| DOCX 导入 | Apache POI `poi-ooxml:5.5.1`（Apache 2.0），仅提取正文段落与表格文字 |
| 可选辅助 | Python 标准库客户端，经 HTTP 调 Java 接口，不访问数据库 |
| 测试 | JUnit 5、真实 MySQL HTTP 集成测试、Playwright 浏览器流程 |

本机验证环境：JDK 21.0.8、Maven 3.9.14、MySQL 8.0.26。Spring Boot 3.5.0 是本项目固定构建版本，**不代表最新补丁或已做漏洞审计**。正式部署前应升级到受支持的安全补丁并重跑回归。

## 2. 先读这些文档

- `docs/01-需求规格说明书.md`：角色、模块、业务规则、验收条件。
- `docs/02-后续项目制作流程规划.md`：已完成基线、后续阶段、交付物和验收门槛。
- `docs/03-架构接口与数据库设计.md`：Java 分层、API、表结构与 Python 边界。
- `docs/04-验证与迁移说明.md`：测试复现、历史数据迁移范围、当前限制。
- `docs/05-模型接入实施与配置指南.md`：本次新增的模型调用、安全开关、数据库变更与分阶段计划。

- `docs/09-合同成员授权与撤权说明.md`：合同共享、权限矩阵、撤权限制、V6 迁移与验收。

- `docs/10-当前代码上传清单与后续实施计划.md`：本次增量状态、源码导航、三轮剩余任务、验收条件与未来部署步骤。

## 3. 启动（自行配置 MySQL）

需要 JDK 21、Maven、MySQL。首次构建会下载 Maven 依赖；**不再是“无需安装第三方运行依赖”方案**。

### 3.1 创建独立数据库和应用用户

在你有权限的 MySQL 中，用管理账号执行下面的示例。先把占位密码换成自己的强随机密码。不要对现有业务数据库执行测试重置。

```sql
CREATE DATABASE zhishen_contracts CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 'zhishen_app'@'localhost' IDENTIFIED BY 'REPLACE_WITH_STRONG_RANDOM_PASSWORD';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
  ON zhishen_contracts.* TO 'zhishen_app'@'localhost';
```

数据库需要预先存在；Flyway 负责建表，不创建 MySQL 服务或数据库账号。示例将迁移与运行权限合并，生产环境应拆成迁移账号和最小权限运行账号。

### 3.2 配置环境并运行

在项目根目录打开 PowerShell：

```powershell
$env:DB_URL='jdbc:mysql://127.0.0.1:3306/zhishen_contracts?useUnicode=true&characterEncoding=UTF-8&serverTimezone=UTC&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true'
$env:DB_USER='zhishen_app'
$env:DB_PASSWORD='替换为你设置的数据库密码'
$env:DEMO_ENABLED='true'
$env:DEMO_PASSWORD='Demo2026!!'
$env:SERVER_PORT='8086'
.\scripts\start.ps1 -Build
```

浏览器访问 `http://127.0.0.1:8086`。使用 `localhost` 也可以，但不要混用两个域名的登录会话。

`DEMO_ENABLED` 默认 false；开启后，仅当 users 表为空时初始化三个账号、两个项目、四份虚构合同。密码至少 10 位且包含字母和数字。演示页快速填充为 `Demo2026!!`，若修改了 `DEMO_PASSWORD`，请自行填写实际密码。

| 账号 | 角色 |
|---|---|
| demo | 项目负责人 |
| reviewer | 复核员 |
| admin | 管理员 |

**注意有两个感叹号，和旧 V5 密码不同。** 重启不会重置账号或密码。不要在已有数据的库上尝试“清库重置”。关闭演示初始化的新空库没有用户，自助注册/正式管理员初始化流程尚未实现。

`SESSION_SECURE=false` 仅匹配当前 HTTP 本机演示。正式 HTTPS/反向代理需要连同 Host/Origin 白名单、Cookie 策略一起改造，不是打开该开关就能公网部署。不要在公网数据库连接中关闭 TLS。

### 3.3 本次工作区的已有演示环境

为验证迁移，本次单独启动了 MySQL `127.0.0.1:13316`，数据位于工作区根目录 `.runtime-v6/mysql`，使用 `zhishen_demo` / `zhishen_test`。没有修改系统 MySQL80 服务中的数据库或账号。

本机私有配置位于 `.runtime/local-env.ps1`，不属于交付源码，包含随机数据库密码，不能上传或分享。独立数据库仍运行时，可以执行：

```powershell
. .\.runtime\local-env.ps1
.\scripts\start.ps1
```

如果重启电脑导致独立实例停止，可用下方脚本启动**已初始化的数据目录**；脚本不初始化或删除数据库，不复用首次初始化的 init-file，也不接管系统服务。保持该终端运行，在另一终端启动网站。

```powershell
.\scripts\start-local-mysql.ps1
```

### 3.4 使用 DeepSeek-V4.1-Flash

本机已经配置 `DEEPSEEK_API_KEY` 时，可先运行不联网预检，再使用专用脚本启动；模型 ID 固定为 `deepseek-flash`，密钥不会写入源码或网页：

```powershell
. .\.runtime\local-env.ps1  # 仅适用于本工作区独立 MySQL；其他数据库按 3.2 配置
.\scripts\start-deepseek.ps1 -Build
```

模型模式会把用户明确确认的合同版本正文发送给 DeepSeek，并可能产生费用。报告与请求会记录 `provider=deepseek`、实际模型和 token 用量；同版本成功报告会复用。先用纯虚构内容验收；第二阶段结果与限制见文档 06，第三阶段异步可靠性见文档 07，配置细节见文档 05。HTTP 模式默认异步：提交返回 202，报告完成后自动显示；失败须明确重试，超时须管理员先核对。

## 4. 十分钟功能体验

1. demo 登录，浏览工作台、合同列表和项目。
2. 模板中心选 A，创建合同并生成模拟报告，定位原文段落。
3. 新建版本，切换到 F；对比历史版本与对应报告。也可上传虚构 DOCX，核对预览后保存，并在版本历史下载对应原件。
4. 提交人工复核，指定 reviewer；用另一浏览器会话处理通过/退回。
5. demo 刷新查看通知；导出报告，归档、恢复。合同详情的“合同成员”可授权 reviewer 持续协作；撤销后新查询拒绝访问。未显式授权时，复核完成即收回临时读取权限。
6. admin 管理成员、查看操作记录；模型模式下进入“模型运行状态”查看队列、用量和核对异常。

默认 `REVIEW_PROVIDER=mock`，仅对 A–H 固定虚构样例生成模拟报告，未知正文仍可保存和人工复核。

DOCX 入口仅接受最多 2 MiB 的 `.docx`，请求上限 3 MiB；ZIP 条目、解压总量、压缩率和提取后正文另有限额。预览不入库，确认时重新上传并核对文件 SHA-256；原件与版本在同一事务保存，删除合同会删除在线原件。TXT 和手动录入保持原样。图片、批注、修订、宏、外部资源、复杂版式、DOC／DOCM、PDF／OCR 不支持；请只使用虚构或充分脱敏内容。5 秒是解析响应目标，**不是恶意文件的硬超时保证**。`zhishen_demo` 仍未执行 V9，启动新 JAR 前须按 [C 阶段数据门禁](docs/12-项目检阅与后续实施计划.md) 单独备份并确认。

2026-10-16 C4 上线前验证：独立测试库含 DOCX 原件的备份恢复、32 路并发读取与 12 路同版本上传竞争已通过；运行依赖的 OSV 公告匹配及第三方 LICENSE／NOTICE 分发材料仍阻断正式发布。详见 [C4 验证结论](docs/12-项目检阅与后续实施计划.md) 与 `verification/phase6-c4-summary.json`。本机测试结果不代表公网容量。

本次已实现 `http` 模型适配器，可对非固定样例正文调用兼容接口；必须由管理员配置服务地址、模型、密钥并开启外发，用户每次确认发送当前版本正文。第二阶段已进行受控 DeepSeek 虚构合同联调；第三阶段新增持久队列、状态轮询、调用账本与管理员核对，本轮仅用本地假模型回归，没有新增真实调用。配置与限制见文档 05。

第三阶段验证：后端 88 项测试（含 18 项新增 MySQL 异步测试）、模型浏览器流程 12 项、网站浏览器流程 25 项全部通过；详细证据、接口及限制见文档 07 和 verification/phase3-tests.log。

历史合同成员授权与撤权基线验证：后端 **106 项**、模型浏览器 **13 项**、网站浏览器 **30 项**、故障恢复演练 **5 项**全部通过；当时 Flyway 已验证 V1–V6。证据见 `verification/phase5-summary.json`。这不是 V7/V8 新增功能的完整验收结论。

2026-10-15 工作包 A 已完成：A1 分页与旧响应隔离、A2 取消/转派及竞争、A3 批量授权/有效期/权限入口均已专项验收。完整后端 128 项与 Edge 35 步通过；金额功能仍默认关闭，B/C/D 尚未完成。最新证据见 `verification/phase6-a3-summary.json`，下一步以 `docs/10-当前代码上传清单与后续实施计划.md` 为准。

第三阶段之后新增运行健康、队列/租约/待核对告警和 Worker 心跳，以及隔离的真实 JVM/数据库连接恢复演练；操作方法和边界见 docs/08-运维告警与故障恢复手册.md。心跳不续期模型请求租约，告警不自动重试。 本轮还修复了跨 JVM 重启时提示词 Map 序列化顺序可能导致模型配置指纹误判的问题，并增加稳定指纹回归测试。

## 5. 测试与 Python

```powershell
# 仅单元测试；MySQL 集成测试会明确标记 skipped
.\scripts\test.ps1
# 可选 Python，只调用 Java API，交互输入网站账号密码
python python-assistant/java_api_client.py summary
# B3 本地离线质量评测；只读取虚构标签和预测 JSON，不调用模型
python python-assistant/evaluate_reports.py --predictions evaluation/mock-predictions-v1.json --output verification/phase6-b3-offline-quality.json
python -m unittest discover -s tests -p 'test_quality_evaluator.py' -v
# DOCX 浏览器流程仅重置本机 zhishen_test，先按 docs/04 设置环境并构建 JAR
node tests/browser-docx.cjs
```

完整 MySQL / 浏览器测试的隔离要求见验证文档。Python 不参与网站启动。没有 Python，也能运行 Java 网站。B3 的协议、指标口径及 Mock 分数限制见 `evaluation/README.md`；随附 Mock 是按标签构造的参考答案，不能解释为真实模型能力。

## 6. 目录

```text
pom.xml
src/main/java/cn/zhishen/contracts/   Java 后端
src/main/resources/static/           网站页面与脚本
src/main/resources/db/migration/     Flyway SQL
src/main/resources/fixtures/         虚构样例，不含真实合同
src/test/java/                       Java 测试
python-assistant/                    可选接口调用工具
scripts/                             启动与测试脚本
docs/                                需求、规划、架构、验证说明
verification/                        本次验证证据
```

## 7. 不要误解的范围

- V5 和 V4 保留历史参考；V6 不再依赖 Python 服务或 SQLite。
- 尚未导入 V5 SQLite 中的用户业务数据；当前 MySQL 是独立虚构演示数据。
- 已有模型接入与受控联调、异步队列及运行管理，但尚未完成法律质量评估、真实账单对账与生产验收；仅支持受限 DOCX 纯文本导入，不支持 DOC、PDF/OCR、通用附件、电子签章、支付、邮件、公开注册。
- 已实现并验收显式合同成员、撤权、批量 viewer 授权、有效期以及任务取消/转派；仅待处理任务提供临时读取权限。历史 pending 数据仍须在业务库升级前逐条核对，不允许用迁移默认值猜测恢复状态。仍无组织租户或编辑者角色；已下载内容无法召回。
- 仅绑定 127.0.0.1，不能直接公开部署，也不应存放真实敏感合同。

## 8. IDE 与源码交付

IntelliJ IDEA 中打开本目录的 pom.xml，选择 JDK 21 并导入 Maven；给 ContractApplication 配置与上文相同的环境变量后运行。不要启动 V5/server.py。

工作区同级的 `智审合同-V6.0-Java-源码与文档.zip` 是保留的旧快照；本轮另生成 `智审合同-V6.0-Java-C阶段源码与文档.zip`，附 SHA256，核验记录见 `verification/phase6-c-package-verification.json`。新包只含源码／文档／白名单验收证据，不含 target/JAR、运行数据库、私有凭据或上传原件。`python scripts/package-source.py` 会拒绝覆盖已有同名包；需要再打包时先指定新的交付文件名。Python 仅用于打包辅助，Maven 构建网站不需要它。

C4 验证后另生成 `智审合同-V6.0-Java-C4验收源码与文档-v3.zip`，包含 C4 JSON 证据与复现脚本，保留旧包。其 SHA-256 见同名 `.sha256` 文件；包中不含私有 SQL 备份和服务器日志。该包记录的是未通过正式发布门禁的验证结果，不是生产上线包。

