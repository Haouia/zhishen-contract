# MCP 接入实施与验收（M1–M3）

**版本：** 0.1（阶段 A 设计稿）
**日期：** 2026-10-22
**归属：** mcp-bridge（本文件归 MCP 流维护）
**状态：** M1 代码部分落地、验收未通过；M2/M3 未启动。原阶段门槛（P0 放行、M1 验收后进入 M2）仍需核对。

> 依据：docs/33-总体优化与MCP接入计划.md 第三章、第四章、第五章；docs/recon-architecture-report.md；docs/runtime-facts.md。
> 红线（任何时候有效）：读取类工具绝不触发模型/Search/Fetch，零隐式付费；绝不发起真实付费模型调用；不修改 V1–V19 迁移；不动业务库 13316（测试用 p0-guard 提供的专用测试实例）；不修改其他流文件；远程 M4 不在本期实现（只留设计留白，不把本机私有 REST 凭证包装成 OAuth）。

---

## 1. 侦察结论与关键事实（阶段 A 已确认）

| 项 | 结论 |
|---|---|
| MCP / 问答 / 法规检索在 src 中现状 | **全部零实现**（recon §11 全量 grep 确认），全部新建 |
| 网页认证模式 | Cookie `session`（HttpOnly）+ `X-CSRF-Token` 写校验 + `LocalSecurityFilter` Host/Origin 校验 + 64KB body 上限；**不能直接收桥的 Bearer 凭证** → 新建 `/api/integrations/mcp/...` 专用接口组（独立 Bearer 校验），签发/撤销仍经网页登录界面 |
| compare_versions 差异逻辑 | 现仅存在于前端 app.js `compareVersions()`（段落级 LCS/DP，按段落内容匹配，显示新增/删除）；后端无实现 → **M1 在 mcp 子包内把该算法移植为 Java**，语义保持一致（不是文字级修订、不判断法律含义、不调模型） |
| 分页/搜索底座 | `CatalogService.list()` 的 DB 端 LIMIT/OFFSET + LIKE 转义 + 白名单排序可复用为 search_contracts 的 SQL 模式；MCP 场景必须额外叠加授权范围过滤 |
| 报告数据结构 | `reports`（version_id UNIQUE，output JSON，mode/provider/model_name/prompt_version/policy_version/input_hash/validation_status/approval_*）→ get_review_result 保留实际来源、立场、规则版本 |
| 任务/评论/版本写入 | `ContractService.action()`（comments/tasks/versions）与 `processTask()` 无自管事务（事务由 ApiService 外层提供）→ M3 确认执行可在 mcp 子包自建事务内复用这些 public 方法（调用允许，改文件禁止） |
| 新静态文件 | **Lead 已在 LocalSecurityFilter 白名单预注册** `/mcp-admin.*`、`/mcp-proposals.*`（2026-10-22 集成提示）；我不改 LocalSecurityFilter.java，直接创建 6 个静态文件即可被服务 |
| 前端 CSP | 严格 CSP `script-src 'self'; style-src 'self'`：新页面**禁止内联 `<script>`/`<style>`/`style=""` 属性/onclick**，一律外部 .js/.css + addEventListener |
| 新 @RestController | 放 mcp 子包自动扫描；更具体 mapping 优先于 `ApiController` 的 `/api/**` 兜底；**不改 ApiService.java**。桥接口组（`/api/integrations/mcp/...`）Bearer 校验不走 Cookie/CSRF；管理端点（`/api/mcp/...`）复用 `AuthService.authorize(token,csrf,write)`（public 方法）做网页会话 + **写操作 `X-CSRF-Token` 校验**；错误格式统一 `{error:{code,message}}` |
| 授权失效联动 | 现有机制：logout=删 session 行；改密=删该用户全部 sessions；停用=users.active=0；恢复=ModelRecoveryTool 清会话/邀请/成员。**MCP 授权校验联查 sessions 存活 + users.recovery_id 比对，即可获得"会话退出/密码重置/停用/数据库恢复后立即失效"**（恢复清空 sessions → 全部授权自然失效），见 §4 |
| 迁移编号 | V30–V31 归 M1，V32 归 M2，V33 归 M3（task-5 已确认分配）；法规快照表 V20–V23 归 R1（r1-analysis），M2 只引用不修改 |
| 构建环境 | Java 21.0.8 LTS、Maven 3.9.14（D:\maven\apache-maven-3.9.14）；`.runtime/maven-repo` 存在但无 MCP SDK 缓存 → 实施时从 Maven Central 下载（允许；绝不调用任何付费模型 API）；构建锁 `.runtime/build.lock` 存在则等待 |

---

## 2. 官方 Java SDK 选型与版本（已查 Maven Central / GitHub Releases 实测）

### 2.1 版本线情况（2026-10-22 查证）

| 版本线 | 最新版本 | 发布时间 | 说明 |
|---|---|---|---|
| **2.x（推荐）** | **2.1.0**（稳定） | 2026-10-15 | 追踪 MCP 规范 **2025-11-25**；2.0.0 于 2026-06-11 GA；STDIO/Streamable HTTP 传输在 core 内置；stdio 修复 `sendMessage` 线程安全 |
| 2.x 预发布 | 2.2.0-M1 | 2026-10-16 | 目标 2026-07-28 无状态规范（新 `io.modelcontextprotocol.modern` 包）→ **不用**（预发布；M4 远程再评估） |
| 1.x（维护线） | 1.1.5 | 2026-10-15 | 旧 API 维护线，仅作回退参考 |
| 0.x（维护线） | 0.18.5 | 2026-10-15 | 旧 API 维护线，仅作回退参考 |

### 2.2 选定方案

- **主选**：`io.modelcontextprotocol.sdk:mcp:2.1.0`（便捷包 = `mcp-core` + `mcp-json-jackson3`，内置 STDIO 传输；单依赖）。
- **备选**（若 Jackson 3 实测有冲突）：`io.modelcontextprotocol.sdk:mcp-core:2.1.0` + `mcp-json-jackson2:2.1.0`（Jackson 2 路径，与主应用 jackson-bom 2.21.8 心智一致）。
- 版本管理用 `io.modelcontextprotocol.sdk:mcp-bom:2.1.0`（import scope）钉死版本。
- 要求 Java 17+；本项目 Java 21 ✓。MIT 许可 ✓。
- 桥内 HTTP 客户端用 JDK 内置 `java.net.http.HttpClient`（不引入额外框架）；桥与主应用零代码共享、依赖完全隔离。
- **2.0 起注意**：`Tool.builder().inputSchema(...)` 参数是 `Map`（JSON Schema dialect，支持 2020-12）；SDK 会按 2020-12 meta-schema 校验内嵌 schema；工具处理器返回 `CallToolResult`（`isError` + content）。实现时以 javadoc（javadoc.io/doc/io.modelcontextprotocol.sdk/mcp-core/latest）核对构造签名（`StdioServerTransportProvider` 的 mapper 参数在 Jackson3 包下为 `tools.jackson.databind.ObjectMapper`）。
- **stdio 规范要点（2025-11-25 传输规范）**：客户端以子进程启动 server；stdin 读请求、stdout 写响应，消息逐行 JSON-RPC、行内不得有换行；**stdout 只能写 MCP 消息**，日志一律写 stderr；stdin EOF 是唯一可移植的优雅退出信号 → 桥读到 EOF 立即退出（码 0）。
- **授权规范要点**：MCP OAuth 2.1 仅适用于 HTTP 传输；stdio 无 OAuth 流程 → 本机凭证通过子进程环境变量注入，属项目私有授权机制，**文档与 UI 明示"非 MCP HTTP OAuth"**（M4 留白）。

### 2.3 兼容矩阵（实测记录义务）

| 组合 | 状态 | 实际版本（Phase B 填写） |
|---|---|---|
| SDK 2.1.0 + Java 21 + MCP Inspector（stdio） | 未实测 | npm 查询到 Inspector 2.12.0；安装依赖下载未完成，不能据此声明兼容 |
| SDK 2.1.0 + Java 21 + 本机 SDK 替身客户端（stdio） | 通过有限实测 | 发现 6 工具；6 次调用在后端断连时均返回 `MCP_BACKEND_UNAVAILABLE`；不等于连通真实主应用 |
| SDK 2.1.0 + 本机替身客户端（SDK `McpClient` stdio，tests 内） | 待实测 | __ |
| SDK 2.1.0 + 可选第三方目标客户端（如 Claude Desktop / Cursor 等支持 stdio 的桌面端） | 待实测（可用即记录，未实测不宣称兼容） | __ |
| 备选：mcp-core+mcp-json-jackson2 组合 | 仅主选失败时启用 | __ |

验收原则（计划 §3.2）：Inspector + 至少一个目标客户端完成工具发现与调用并记录实际版本；**未经实测的客户端不宣称兼容**。验收默认本机替身，不产生模型费用。

---

## 3. 桥模块结构（mcp-bridge/，独立 Maven 模块）

```
mcp-bridge/
  pom.xml                  # 独立 pom，parent 不用 spring-boot；不并入主 reactor；maven-shade 打可执行 jar
  src/main/java/cn/zhishen/contracts/bridge/
    BridgeMain.java        # main：读 env → 建 StdioServerTransportProvider → McpServer.sync(...) → 注册 6 工具 → stdin EOF 退出
    ReferenceServerMain.java  # M2：参考资料只读 server（同一模块第二主类，--mode 由 shade 配置两个 main 或两个 jar）
    BridgeConfig.java      # MCP_BASE_URL（默认 http://127.0.0.1:8086）、MCP_TOKEN（必填）、超时参数
    BackendClient.java     # java.net.http：POST /api/integrations/mcp/...，Authorization: Bearer，JSON；桥请求不带 Origin/Cookie（本地模式 LocalSecurityFilter 放行；公网模式按设计拒绝，属 M4 范围）
    ToolSpecs.java         # 6 工具的 Tool + inputSchema（Map 形式 JSON Schema 2020-12）
    Handlers.java          # 各工具：参数预处理（分页/分段上限）→ BackendClient → 结构化 JSON + 可读文本 → CallToolResult
    ErrorMapping.java      # 后端 REST 错误码 → 稳定业务错误码（协议错误与业务错误分离）
  src/main/resources/logback.xml  # 日志仅 stderr（console appender 定向 System.err），stdout 零污染
  README.md                # 构建/运行/Inspector 配置示例/凭证说明（私有凭证，非 OAuth）
```

- 桥**不直连数据库、不持有模型密钥**；一切数据经受限凭证 REST 从主应用获取。
- stdout 纯净性：SDK stdio 传输写 stdout；桥自身与 SDK 日志全部 stderr；启动不打印横幅。验收项：抓 stdout 逐行断言均为 JSON-RPC 消息。
- 凭证注入：子进程环境变量 `MCP_TOKEN`（一次性明文，仅创建授权时显示一次）；`MCP_BASE_URL` 默认 `http://127.0.0.1:8086`。
- 断连行为：后端 401/403 → 工具返回 `isError=true` 业务错误（提示"授权失效，请重新授权"），桥进程不退出；stdin EOF → 进程退出；后端宕机（连接失败/超时）→ 工具返回明确失败，不使用预设结果替代成功响应（计划 §4.4）。
- 协议错误 vs 业务错误：JSON-RPC 解析/校验错误由 SDK 按协议错误处理（-32700/-32602 等）；后端业务拒绝（越界参数、越权、不存在、未就绪）一律走 `CallToolResult.isError=true` + 稳定业务错误码（JSON 内附 `code`），不污染协议层。
- Inspector 配置示例（写入 README 与 docs/38 §9）：
  ```json
  {"mcpServers":{"zhishen":{"command":"java","args":["-jar","C:\\Users\\legion\\Desktop\\project-01\\智审合同-V6.0-Java\\mcp-bridge\\target\\mcp-bridge-1.0.0.jar"],
    "env":{"MCP_BASE_URL":"http://127.0.0.1:8086","MCP_TOKEN":"<创建授权时显示的一次性凭证>"}}}}
  ```

---

## 4. M1 后端设计：授权、接口组、6 工具

### 4.1 授权表与凭证方案（V30__mcp_authorizations.sql，M1）

```sql
CREATE TABLE mcp_authorizations (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  user_recovery_id CHAR(36) NULL,          -- 创建时 users.recovery_id 快照；恢复后不匹配→全量失效防线
  session_token_hash CHAR(64) COLLATE ascii_bin NOT NULL,  -- 创建会话 token 的 sha256（绑定创建会话；不存原文）
  client_label VARCHAR(120) NOT NULL,       -- 客户端名称=用途标签，非已验证身份（UI 明示）
  purpose VARCHAR(500) NOT NULL,            -- 用途说明
  token_hash CHAR(64) COLLATE ascii_bin NOT NULL UNIQUE,   -- 服务端只存凭证 sha256
  tools JSON NOT NULL,                      -- ["search_contracts",...] 授权工具清单
  scope JSON NOT NULL,                      -- {"contract_ids":[...]|null,"project_ids":[...]|null}；null=创建者当前可访问的全部
  metadata_only INT NOT NULL DEFAULT 1,     -- 默认只开元数据
  body_enabled INT NOT NULL DEFAULT 0,      -- 正文另行选择
  reports_enabled INT NOT NULL DEFAULT 0,   -- 报告另行选择
  proposals_enabled INT NOT NULL DEFAULT 0, -- M3 proposal:create 能力（单独开关）
  expires_at DATETIME NOT NULL,             -- = min(now+1h, 创建会话 expires)；1 小时为上限
  revoked_at DATETIME NULL, revoked_by BIGINT NULL,
  last_used_at DATETIME NULL,
  created_at DATETIME NOT NULL,
  FOREIGN KEY(user_id) REFERENCES users(id),
  INDEX mcp_auth_token(token_hash), INDEX mcp_auth_user(user_id), INDEX mcp_auth_expiry(expires_at)
) ENGINE=InnoDB;
CREATE TABLE mcp_audit (                   -- §4.1 接口与数据变化：MCP 授权、调用审计
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  authorization_id BIGINT NOT NULL,
  tool_name VARCHAR(40) NOT NULL,
  target_ref VARCHAR(160) NOT NULL DEFAULT '',   -- 目标对象标识（如 contract_id:version_id），不存正文
  status VARCHAR(24) NOT NULL,              -- SUCCEEDED / DENIED / INVALID / UNAVAILABLE
  error_code VARCHAR(64) NULL,
  request_hash CHAR(64) NULL,               -- 参数摘要 sha256（通用日志不落完整正文）
  created_at DATETIME NOT NULL,
  FOREIGN KEY(authorization_id) REFERENCES mcp_authorizations(id),
  INDEX mcp_audit_auth(authorization_id, created_at)
) ENGINE=InnoDB;
```

V31__mcp_authorization_fences.sql（M1 预留）：实现期按需补充索引/防线列（如服务端级 `feature_enabled` 开关表 `mcp_settings` 一行开关，M1/M2/M3 独立开关默认关闭——对应计划 §3 "各阶段有独立开关，默认关闭"）。**V31 具体内容以实现为准，不改动 V30 已发布文件。**

凭证与生命周期规则（对应计划 §3.2 全部条款）：

1. 凭证 = 256-bit SecureRandom → base64url（43 字符，同 `Values.token()` 风格）；**仅首次显示**（创建响应返回一次），服务端只存 `sha256`。
2. 有效期 = `min(now+3600s, 创建会话的 expires)`；创建时记录 `session_token_hash`。
3. **校验算法（每次桥调用）**：`sha(token)` 经 `ascii_bin` 索引精确命中 → 未撤销 → 未过期 → `users.active=1 AND credential_reset_required=0` → `user_recovery_id` 匹配 → **创建会话仍存活**（`SELECT 1 FROM sessions WHERE token=a.session_token_hash AND expires>now`）。实现未做常量时间字节比较，不据此宣称该性质；256-bit 随机凭证与统一错误信息降低猜测风险。由此：撤销、到期、账号停用、密码重置（删会话）、创建会话退出（logout 删行）、数据库恢复（恢复程序清空 sessions + users.recovery_id 变化）→ **立即失效**；普通重启不删 sessions → 尚有效授权保留 ✓。
4. 实际权限 = **用户当前权限 ∩ 授权工具能力 ∩ 选定数据范围**：每工具在 `ContractService.access()` 现有对象级鉴权之上，再叠加 `tools` 清单与 `contract_ids/project_ids` 过滤；工具参数**不能指定用户身份/角色/任意查询**（不接受任何 user_id/role/SQL 参数）。
5. 客户端名称是用途标签：创建页与授权页明示"客户端名称用于记录用途，不是已验证的客户端身份；撤权可停止后续读取，无法删除客户端已保存的副本；数据将交给所选外部客户端"。

### 4.2 专用接口组 `/api/integrations/mcp/...`（mcp 子包 @RestController，自动扫描，不改 ApiService）

桥侧（Bearer 校验，全部 POST JSON，Authorization: Bearer `<token>`；专用接口组不走 Cookie/CSRF；桥不带 Origin/Cookie，本地模式 LocalSecurityFilter 放行，**公网模式不支持桥直连（属 M4 范围），本地模式实测**）：

| 端点 | 对应工具 | 说明 |
|---|---|---|
| `POST /api/integrations/mcp/search/contracts` | search_contracts | 复用 CatalogService 谓词模式 + 授权范围过滤 |
| `POST /api/integrations/mcp/contracts/{cid}/versions/{vid}/paragraphs` | read_contract_version | 分段读取（≤20 段/次） |
| `POST /api/integrations/mcp/reports/locate` | get_review_result | 按 contract+version 定位报告，返回来源/立场/规则版本 |
| `POST /api/integrations/mcp/tasks` | list_review_tasks | 实时检查任务与合同访问权限 |
| `POST /api/integrations/mcp/contracts/{cid}/compare` | compare_versions | 后端 LCS 段落差异，不调模型 |
| `POST /api/integrations/mcp/legal-sources/locate` | read_legal_source | 读已保存法规快照，不隐式联网 |
| `POST /api/integrations/mcp/proposals` / `GET .../proposals/{id}` | M3 create_proposal 等 | 见 §6 |

管理侧（Cookie 会话 + `X-CSRF-Token`，经 mcp 子包控制器复用 `AuthService.authorize`）：`GET/POST /api/mcp/authorizations`、`DELETE /api/mcp/authorizations/{id}`（创建=仅登录用户；admin 可列全部/撤销任意）、`GET/POST /api/mcp/proposals/{id}/confirm|reject`（M3 确认页）。写入审计：创建/撤销/确认写 `audit` 表；桥调用写 `mcp_call_audit`。

### 4.3 稳定业务错误码（一致对外）

| 码 | HTTP | 场景 |
|---|---|---|
| `MCP_AUTH_INVALID` | 401 | 凭证无效/过期/撤销/会话退出/恢复后 |
| `MCP_CAPABILITY_DENIED` | 403 | 工具不在授权能力清单（含 proposal:create 未开） |
| `MCP_SCOPE_DENIED` | 403 | 对象在授权数据范围外 |
| `MCP_OBJECT_UNAVAILABLE` | 404 | **对象不存在或无权访问（统一对外，不泄露存在性）** |
| `MCP_LEGAL_UNAVAILABLE` | 503 | 法规快照未就绪/未启用（V20–V23 未完成时） |
| `INVALID_REQUEST` | 400 | 参数越界/非法（分页上限、未知枚举等） |

- 权限不足与对象不存在 → 同一 `MCP_OBJECT_UNAVAILABLE`（与现有 web 端"合同不存在或无权访问"一致）。
- 桥把 REST 错误码直接映射到 `CallToolResult.isError` + `code` 字段；**协议层错误（JSON-RPC）由 SDK 处理，与业务错误严格分离**。
- 只读标记只是客户端提示：SDK 工具注解/描述标注只读，实际限制全部由服务端执行（M1 接口组无任何写路径）。

### 4.4 6 工具 Schema 草案（输入 JSON Schema 2020-12 / 输出结构）

共同约定：列表默认 `page_size=20`、上限 50（>50 → INVALID_REQUEST）；正文分段默认/上限 20 段/次（>20 → INVALID_REQUEST）；返回 = 结构化 JSON + 可读文本（`text` 字段为人读摘要），含版本与来源标识。

**1) search_contracts** — 授权范围元数据检索
- 输入：`query`(≤80,可选) `project_id`(可选) `category`(技术服务|货物采购|住宅租赁|劳动合同,可选) `status`(draft|reviewed|in_review|approved|changes_requested|archived,可选) `page`(≥1,默认1) `page_size`(默认20,≤50) `sort`(updated|created|title) `direction`(asc|desc)
- 输出：`{items:[{contract_id,title,counterparty,category,status,project_id,project_name,version_count,latest_version_no,updated_at}], total, page, page_size, pages, text}`
- 范围：授权 contract_ids/project_ids ∩ 用户当前可访问（readScope）；SQL 层过滤，不在应用内存过滤。

**2) read_contract_version** — 分段读取指定版本
- 输入：`contract_id`(必填) `version_id`(与 version_no 二选一) `version_no` `offset_paragraph`(1-based,默认1) `limit`(默认20,≤20)
- 输出：`{contract_id, version_id, version_no, note, created_at, total_paragraphs, offset_paragraph, has_more, paragraphs:[{paragraph_no,text}], source:{kind:"contract_version", contract_id, version_id, retrieved_at}, text}`
- 需要 `body_enabled=1`；`metadata_only` 模式下拒绝正文读取（MCP_CAPABILITY_DENIED）。

**3) get_review_result** — 报告与来源
- 输入：`contract_id`(必填) `version_id`(可选，缺省最新有报告的版本) `report_id`(可选，二选一)
- 输出：`{report_id, contract_id, version_id, version_no, mode("mock"固定结果|"http"AI生成), provider, model_name, prompt_version, policy_version, sample_id, validation_status, approval_reference, approval_sha256, created_at, checks:[{rule_code,rule_name,outcome,risk_level,paragraph_no,evidence_text,reason,suggestion}], source:{kind:"review_report", ...}, text}`
- **保留实际来源、立场、规则版本**；`mode/provider` 原样来自 reports（"固定结果"或"AI 生成"由调用方按 mode 展示）；需要 `reports_enabled=1`。不触发任何模型调用。

**4) list_review_tasks** — 复核待办
- 输入：`contract_id`(可选) `status`(pending|approved|changes_requested|cancelled,可选) `page` `page_size`
- 输出：`{items:[{task_id,contract_id,contract_title,version_id,version_no,title,assignee_id,assignee_name,creator_id,creator_name,due_date,status,decision,created_at,completed_at}], total, page, page_size, text}`
- 实时检查：仅返回（授权范围 ∩ 用户当前对合同仍有访问权）的任务；撤权/任务完成即时反映。

**5) compare_versions** — 两版本差异（复用现有差异逻辑）
- 输入：`contract_id`(必填) `base_version_id|base_version_no` `target_version_id|target_version_no`（目标≠基准）
- 输出：`{contract_id, base:{version_id,version_no}, target:{version_id,version_no}, summary:{unchanged,removed,added}, rows:[{type:"unchanged"|"removed"|"added", base_paragraph_no, target_paragraph_no, base_text, target_text}], algorithm:"paragraph_lcs", notice:"按段落内容匹配，非文字级修订，不判断法律含义", text}`
- 实现：app.js `compareVersions()` 的 LCS/DP 段落匹配移植到 mcp 子包（Java）；**不调用模型**。

**6) read_legal_source** — 已保存法规快照（不隐式联网更新）
- 输入：`source_id`(必填，legal_sources.id) `article_no`(可选，条号) `offset` `limit`(≤50)
- 输出（字段口径同 R1 legal_sources/legal_articles，见 §7）：`{document:{id,name,issuing_authority,document_no,publish_date,effective_date,effectiveness_status,source_url,fetched_at,snapshot_no,summary}, articles:[{article_no,content,verified}], notice:"快照时间为抓取时间，不代表已核验当前规定；待核实条目已标注", text}`
- 数据来自 R1 流 V23 法规快照表（只读，或经 `LegalSourceService` 只读方法）；**绝不隐式联网**（在线检索走 R1 的 LegalSearchClient 且其默认离线开关；MCP 工具路径不含任何联网代码）；`content=NULL`（待核实）条目显式标注，不以摘要冒充法条原文。V23 未完成时返回 `MCP_LEGAL_UNAVAILABLE`（"法规快照尚未就绪"）。

---

## 5. M2 设计：本机只读参考库 + MCP Client（V32 归 M2）

### 5.1 目录与资料格式（应用管理目录 `reference-library/`）

```
reference-library/                      # 根=应用管理目录（配置固定，模型/网页不可指定）
  index.json                            # 资料索引（管理入口生成）：id→{kind,source,version,summary,status,path,sha256}
  legal/<snapshot-no>-<digest前12>/manifest.json   # 法规快照（不可变）：字段口径同 R1 legal_sources（name/issuing_authority/document_no/publish_date/effective_date/effectiveness_status/source_url/fetched_at/summary/digest/snapshot_no）
  legal/<snapshot-no>-<digest前12>/articles/<article_no>.txt  # 条号级正文（content；待核实条目缺文件并标注，不写摘要冒充）
  templates/<template-id>/              # 四类合同结构模板（技术服务/货物采购/住宅租赁/劳动合同）+ 来源/版本/摘要/状态；正文模板由 R3 起草流产出，格式/目录约定待 r3-draft-export 回复后回填
```

- **更新形成新快照**：管理入口更新 → 新建 `legal/<新 snapshot-id>/` + 更新 index 指向；旧引用保留原快照目录（不可变）。法规与模板分开标识来源与用途（`kind=legal|template`）。
- **检索能力复用**：index.json 内存索引 + 关键词匹配（不另建数据库/检索系统）；字段与 R1 参考资料格式一致（§7 对齐）。
- 资料 ID 规范：`legal:<snapshot-id>` / `legal:<snapshot-id>:<article_no>` / `template:<template-id>`。

### 5.2 路径安全校验（资料读取的强制步骤）

1. ID 白名单字符集（`[A-Za-z0-9:_-]`，长度上限），拒绝 `..`、`/`、`\`、绝对路径、盘符。
2. ID → 相对路径 → `Paths.get(root).resolve(rel).normalize()` → 必须 `startsWith(root)`。
3. **`toRealPath()` 校验真实路径仍在 root 内**：拒绝逃逸目录的符号链接/junction（Windows 下 junction 视为同风险）。
4. index.json 中登记 `sha256`，读取时核对文件摘要；未登记的文件不可读（资料范围变化需管理入口重新核验索引）。
5. 工具清单/服务器程序/资料范围变化后：管理入口强制重新生成 index 并重新核验（校验失败拒绝启动/拒绝读取）。

### 5.3 进程与生命周期（主应用管理子进程）

- 子进程 = `mcp-bridge` 模块的第二主类 `ReferenceServerMain`（同一 JAR）：stdio 只读参考资料 server，暴露 `search_reference_documents`、`read_reference_document`；**只读本机目录，零联网、零付费**。
- 启动规格固定：`app.mcp-client.command`（固定 java 可执行文件）、`args`（固定 `-jar <jar路径> --mode reference --root <root>`）、最小环境（显式白名单 env 传递）。**模型和网页不能指定 shell、命令、环境变量、任意目录或任意 MCP 地址**（创建/编辑接口不接受这些字段）。
- 主应用侧用 SDK `McpClient`（stdio 传输）连接该子进程；**关闭功能（M2 开关）或应用退出时结束所管理子进程**：Spring `@PreDestroy` + JVM shutdown hook，`Process.destroy()` → 超时 `destroyForcibly()`；桥 stdin EOF 也自然退出（§3）。
- 工具清单变化（如 M2 新增工具）→ 升级 JAR 后重新核验（版本号记录在 `mcp_settings`）。

### 5.4 运行边界

- 本机参考检索不触发付费；**实时法规更新继续走现有联网费用服务（R1 的 Search/Fetch）**，M2 只读已保存快照。
- 子进程超时/不可用（调用超时如 10s）：展示**已有结果**并附资料状态说明（"资料服务不可用，以下为最近可用结果"），不伪造成功。
- 第三方网盘/知识库：代码留接入位置（Provider 接口 + 配置占位），未指定来源和账号前**不自动连接**。
- 外部资料作为输入数据处理：不授予权限、不修改系统指令（与 MCP 安全最佳实践一致）。

---

## 6. M3 设计：受控写入提案（V33 归 M3）

### 6.1 表与状态机（V33__mcp_proposals.sql）

```sql
CREATE TABLE mcp_proposals (
  id CHAR(36) COLLATE ascii_bin PRIMARY KEY,      -- UUID
  authorization_id BIGINT NOT NULL,               -- 发起授权记录
  user_id BIGINT NOT NULL,                        -- 发起用户（仅此用户可在网页确认）
  action VARCHAR(32) NOT NULL,                    -- add_comment | create_review_task | save_version
  target_contract_id BIGINT NOT NULL,
  target_version_id BIGINT NULL,                  -- save_version 的基准版本；tasks/评论记录当时最新
  payload JSON NOT NULL,                          -- 完整拟执行内容（评论全文/任务标题+指派人+截止/新版本正文）
  target_facts TEXT NOT NULL,                     -- 目标版本或事实摘要：version_id+number+内容 sha256(+合同状态)
  idempotency_key CHAR(64) COLLATE ascii_bin NOT NULL,  -- 幂等标识（发起方提供 id 的 sha256 或直接存）
  status VARCHAR(16) NOT NULL DEFAULT 'pending',  -- pending|executed|rejected|expired
  expires_at DATETIME NOT NULL,                   -- ≤ now+15min 且 ≤ 授权 expires_at
  result JSON NULL,                               -- 执行结果（与审计关联）
  confirmed_at DATETIME NULL, executed_at DATETIME NULL, rejected_at DATETIME NULL,
  created_at DATETIME NOT NULL,
  FOREIGN KEY(authorization_id) REFERENCES mcp_authorizations(id),
  FOREIGN KEY(user_id) REFERENCES users(id),
  FOREIGN KEY(target_contract_id) REFERENCES contracts(id),
  UNIQUE KEY proposal_idempotent(authorization_id, idempotency_key),
  INDEX proposal_status(status, expires_at),
  CONSTRAINT proposal_action CHECK(action IN ('add_comment','create_review_task','save_version')),
  CONSTRAINT proposal_status CHECK(status IN ('pending','executed','rejected','expired'))
) ENGINE=InnoDB;
```

状态机：

```
create(需 proposal:create 能力) → pending
pending + 网页 confirm(重检全部条件) → executed（执行与完成标记同一事务）
pending + 网页 reject → rejected
pending 过期/授权失效/条件变化 → expired（惰性判定：读取或执行前重检时标记）
重复 create（同 authorization+idempotency_key）→ 返回已有 pending 提案（幂等，只产生一次业务结果）
重复 confirm → 409 幂等冲突（只产生一次业务结果）
```

### 6.2 动作与规则

- **首批动作**：`add_comment`（添加合同评论）、`create_review_task`（创建人工复核任务）、`save_version`（保存合同草稿或新版本）。执行复用 `ContractService.action()` 的 comments/tasks/versions 路径（public 方法，在 mcp 子包事务内调用）。
- **不开放**：删除合同、修改成员权限、通过人工复核、直接采纳 AI 候选、发起付费调用（任何含模型的路径）——不在 action 枚举、工具 schema 与执行代码中出现。
- **创建提案本身是写入**：需要授权单独开启 `proposals_enabled`（proposal:create 能力），不能标记为只读；M3 工具：`create_proposal`（输入含 action/target/payload/目标事实/幂等 id）、`list_my_proposals`（只读查询自己提案）、`get_proposal`（按 id 查询状态，只读）。
- **确认执行**（网页 mcp-proposals.html，Cookie/CSRF，MCP 不获得网页确认凭证）：
  1. 仅发起授权的用户本人可见可确认（admin 可见不可代确认）；
  2. 页面展示**具体变更**（评论全文；任务标题/指派人/截止日期；新版本全文与目标版本 diff），不只展示动作名；
  3. 确认时重检：授权仍有效（§4.1 校验算法）→ 用户当前权限（`contracts.access`）→ 合同状态（versions/tasks 的既有状态机要求）→ 目标版本最新性 + 内容 sha256 匹配 → 提案未过期；
  4. 执行（调用 contracts.action / 等价 SQL）与提案标记 `executed` **在同一数据库事务**；
  5. 版本变化/撤权/到期/事实变化 → 提案置 `expired`，需重新生成；
  6. 普通重启保留未过期状态；**数据库恢复后全部待执行提案作废**（同 §4.1 防线：sessions 清空 + user_recovery_id 比对 + 惰性过期）；
  7. 已完成提案保留结果与审计关联（result + audit 行 + mcp_call_audit），不回写删除。

---

## 7. 与 R1 流（r1-analysis）的法规快照对齐（已回复，2026-10-22）

r1-analysis 回复要点（其 DDL 草案在 docs/35-R1实施与验收.md §3.5/§3.10）：

- **V20–V23 归属 R1**：V20=contracts 加列（contract_type/our_role）+ analysis_rule_versions；V21=contract_analyses、analysis_facts、analysis_fact_evidence、analysis_checks；V22=analysis_revisions、analysis_revision_reviews、analysis_revision_adoptions；V23=legal_sources、legal_articles、analysis_legal_refs。**我的 V30–V33 只引用表名与字段，不写任何 R1 内容**。
- **法规快照字段口径（M1/M2 复用）**：文档级 `legal_sources`：name(200)、issuing_authority(120)、document_no(80)、publish_date、effective_date、effectiveness_status(EFFECTIVE|REVISED|REPEALED|UNVERIFIED)、source_url(500)、fetched_at、summary、digest(快照指纹)、snapshot_no；版本化 = **不可变行+新行**，UNIQUE(name,snapshot_no)，旧引用经 legal_source_id 指向旧行原样保留。条级 `legal_articles`：source_id、article_no(32)、content TEXT（NULL=待核实，绝不写入摘要/搜索文本冒充原文）、verified TINYINT(1)。
- **复用边界**：R1 提供 `cn.zhishen.contracts.analysis.LegalSourceService`（listSnapshots()/readArticle(id) 只读方法）与 LegalSearchClient（在线封装，`app.legal.online-enabled=false` 时任何在线检索 403 LEGAL_OFFLINE）。**M1 `read_legal_source` 直接读 DB 快照表（或经 LegalSourceService 只读方法），零联网**；**M2 本机参考库是独立文件库**，复用"快照格式与检索口径"（字段命名同 legal_sources/legal_articles），`search_reference_documents` 不直连 DB，与 R1 无表级依赖。降级路径已确认：V23 未完成时 M1 工具返回"法规快照尚未就绪"（MCP_LEGAL_UNAVAILABLE）。
- **四类合同结构模板**：R1 产出 `src/main/resources/analysis/rules-r1.json`（规则元数据：每类事实键/检查码/中文标签/角色对/rule_version）——仅作 M2 资料格式参考；**合同正文结构模板由 R3 起草流产出**。r3-draft-export 回复（2026-10-22，详见 docs/37 §2.6）：
  - 真源文件 `src/main/resources/drafting/templates-r3.json`；字段：`template_id`（如 TECH_SERVICE-r3-draft-v1）、`contract_type`（中文四值）、`rule_set_code`（TECH_SERVICE|GOODS_PURCHASE|HOUSING_LEASE|LABOR_CONTRACT，与 R1 一致）、`template_version`（初版 r3-draft-v1）、`role_pairs`（PARTY_A/PARTY_B+中文标签）、`clauses[]`（no"第一条"/title/fact_keys/body 含 {fact_key} 占位）。
  - 版本管理：修订=新 template_version+新文件内容，旧引用保留原版本字符串；**M2 侧做快照时自行存副本+版本摘要+状态，引用旧快照不受影响**。元数据接口 `GET /api/drafting/types`。
  - 结构（JSON schema）现在即可作 M2 开发口径；M2 首版若 R3 未定型，用"模板未就绪"占位降级（r3 已确认可行）。
  - **M2 参考库把 R1 rules-r1.json（规则模板）与 R3 templates-r3.json（正文模板）并列为两类资料**（fact_keys/role_pairs 口径一致）。
- **时间**：V20–V23 于阶段 B（"P0 完成"放行后）实施，预计 2–4 个工作轮定型；我 M1 的 read_legal_source 按其草案字段实现，联调时以 docs/35 §3.5 最终 DDL 为准。

---

## 8. 前端页面结构（mcp 流静态文件）

- `static/mcp-admin.html/js/css`（Terra 视觉复用 style.css token；CSP：外链 js/css、addEventListener、无内联脚本样式/onclick）：
  - 授权列表（状态/客户端标签/用途/工具/范围/到期/最近使用/撤销）+ 创建表单（客户端名称、用途说明、工具勾选、范围选择：全部合同或按项目/合同勾选、正文/报告/提案能力开关）+ **一次性凭证弹窗**（风险说明：数据将交给所选外部客户端；客户端名称非已验证身份；撤权不能删除已保存副本）+ 撤销。
  - 管理员可列全部/撤销任意；普通用户管理自己的授权。
  - **参考资料管理入口**（M2）：上传/更新法规快照与模板 → 形成新快照 → 重新核验 index；展示资料状态/来源/版本/摘要；不自动连接第三方网盘/知识库（留占位说明）。
- `static/mcp-proposals.html/js/css`：提案确认页 —— pending 提案列表（发起用户本人），逐条展示具体变更（评论全文/任务明细/新版本 diff），确认/拒绝按钮，执行结果与失效原因展示；过期/失效提案置灰并说明"需重新生成"。
- 导航：`navItems` 加"MCP 接入"入口（admin 菜单加管理页；确认页入口放消息/工作台提示）。**改 app.js/index.html 需与 P0-5 文案清理错开（task-5 完成后）**。
- `LocalSecurityFilter` 白名单新增 6 个静态文件（最小 diff，仅新增条目，与 Lead 协调）。

---

## 9. 测试与验收清单（M1→M2→M3）

### 9.1 M1（task-9）验收矩阵

| 类别 | 用例 | 手段 |
|---|---|---|
| 协议 | Inspector 完成工具发现（tools/list 返回 6 工具与 Schema）与调用（tools/call 每个工具至少一次），记录 Inspector 实际版本 | MCP Inspector 实测 |
| 客户端 | 至少一个目标客户端完成发现与调用并记录实际版本；本机替身客户端（SDK McpClient stdio）为默认；第三方客户端可用即记录，未实测不宣称兼容 | 本机替身 + 可选第三方 |
| 纯净性 | stdout 逐行均为 JSON-RPC；日志/横幅全在 stderr | 抓流断言 |
| 到期 | 创建 1 分钟短 TTL 授权（测试开关允许调低）→ 到期后调用被拒 `MCP_AUTH_INVALID` | MySQL 集成 |
| 撤权 | 撤销后立即拒；会话退出（logout）后拒；密码重置后拒；账号停用后拒 | MySQL 集成 |
| 越界参数 | page_size=51 拒；read 版本 limit=21 拒；未知枚举/负数/超长 query 拒（INVALID_REQUEST） | 单元+集成 |
| 范围 | 授权 A 合同调用 B 合同 → `MCP_SCOPE_DENIED`；无正文权限读正文 → `MCP_CAPABILITY_DENIED` | 集成 |
| 一致对外 | 不存在合同与无权合同 → 同一 `MCP_OBJECT_UNAVAILABLE` | 集成 |
| 分页 | 默认 20/上限 50；OFFSET 跨页无重复无遗漏（与 CatalogService 谓词一致） | 集成 |
| 断连 | 后端停机 → 工具返回明确失败（非预设结果）；桥 stdin EOF → 进程退出码 0 | 手工/集成 |
| 资料注入 | 工具参数注入指令文本 → 仅作为数据返回/仅过滤，不执行任何指令 | 单元+手工 |
| 来源展示 | get_review_result 输出 mode/provider/prompt_version/policy_version 与实际记录一致 | 集成 |
| 零付费 | 全链路无模型/Search/Fetch 调用（代码路径审计 + 日志断言） | 静态审计 |
| 审计 | mcp_call_audit 每调用一行（SUCCEEDED/DENIED/...），不含正文 | 集成 |

### 9.2 M2（task-10）验收矩阵

- 工具发现与调用（search_reference_documents/read_reference_document）；index 检索命中与摘要。
- 路径安全：`../`、绝对路径、`legal:..` 类 ID、symlink/junction 逃逸 → 全部拒绝；未登记文件不可读；改资料后 index 重核验。
- 生命周期：M2 开关关闭/应用退出 → 子进程终止（进程句柄消失）；子进程崩溃 → 展示已有结果 + 资料状态说明；超时策略实测。
- 零付费断言；快照更新 → 新 snapshot 目录 + 旧引用保留原快照（内容比对）。
- 法规/模板分开标识来源与用途（kind 字段贯穿）。

### 9.3 M3（task-11）验收矩阵

- 幂等：同 idempotency_key 重复 create → 单一提案；重复 confirm → 仅一次业务结果（评论/任务/版本各断言行数=1）。
- 失效：版本变化后 confirm 拒（target sha256 不匹配）；撤权/到期后 create 与 confirm 均拒；过期提案惰性置 expired。
- 权限：非发起用户不可见/不可确认；admin 不可代确认；网页确认走 Cookie/CSRF（桥凭证无法确认）。
- 事务：执行动作与 executed 标记同事务（注入失败场景验证回滚一致性）。
- 展示：确认页展示具体变更（评论全文/任务明细/新版本 diff），非笼统名称。
- 恢复：模拟恢复（清 sessions + 改 recovery_id）后 pending 提案全部失效。

### 9.4 交付物（计划 §5.4）

代码 + V30–V33 + mcp 静态文件 + `src/test/java/cn/zhishen/contracts/mcp/` 测试 + 本文件 M1/M2/M3 各章的实施记录与验收证据（工具 Schema、权限矩阵、客户端配置示例、兼容记录、截图、已知问题）。

---

## 10. 文件所有权与协调约束

| 我（mcp-bridge）可写 | 协调点（不写） |
|---|---|
| `mcp-bridge/**`、`src/main/java/cn/zhishen/contracts/mcp/**`、V30–V33 迁移、`static/mcp-*.*`（6 文件）、`src/test/java/cn/zhishen/contracts/mcp/**`、`docs/38-*.md` | `LocalSecurityFilter.java`（Lead 已预注册白名单，我不改）；`app.js/index.html` 导航接入（等 task-5 完成）；V20–V23（引用不修改）；ApiService.java（不动） |

## 11. 开放问题与风险

1. **R1 法规快照迁移 V20–V23 当前未落库**：`read_legal_source` 暂时只返回 `MCP_LEGAL_UNAVAILABLE`；M2 资料格式仍需与最终 R1 实现联调。
2. SDK 2.1.0 桥已构建并完成有限 stdio 实测；Inspector 与真实主应用端到端兼容仍待验证。
3. M2 的"参考资料 server 子进程"与主应用 SDK Client 的兼容版本必须同源（同一 JAR 内两主类保证协议一致）。
4. Inspector/第三方客户端在 Windows 上 stdio 编码（UTF-8）与中文内容需实测记录。
5. `mcp_settings` 开关行（M1/M2/M3 独立开关默认关闭）在 V31 落地，配置键走 `application.yml`（`app.mcp.*`）。

## 12. 2026-10-22 实施与验收记录（续）

此节记录实际检查，不把设计稿中的“待实测”当作通过。§1 的“零实现”是阶段 A 的历史快照；本次续作开始时仓库中已存在未完成的 M1 授权/工具类与 V30/V31，尚无完整可运行 MCP 桥。

### M1 已落地但未验收

- 后端：V30 授权/审计表、V31 阶段开关；管理端签发/列出/撤销端点及 6 个受限只读端点；工具清单、范围与当前对象权限相交；授权绑定原会话，token 仅返回一次。修复了授权行 id 与用户 id 混用、无前缀 `version_id` 无法读取；损坏的 scope 现在拒绝而非放行；纯元数据模式禁止正文/报告；布尔字段与整数分页严格校验。
- 桥：独立 `mcp-bridge` Maven 模块，SDK 2.1.0 stdio server、6 个工具 schema、JDK HTTP 本机转发、业务错误映射与 EOF 退出逻辑；本机私有凭证配置示例见 `mcp-bridge/README.md`。已构建并完成下表的有限协议实测，尚未通过 Inspector 或真实主应用端到端验收。
- 页面：`/mcp-admin.html` 提供一次性凭证、工具与范围选择、列表和撤销；主站账号菜单已有入口，MockMvc 验证页面可取与签发/列出接口，尚未做真实浏览器交互验收。
- 法规快照：当前仓库没有 V20–V23，`read_legal_source` 仅能以 `MCP_LEGAL_UNAVAILABLE` 降级；不联网、不伪造法条。

### 已通过的有限检查

| 检查 | 命令或手段 | 结果 |
|---|---|---|
| 主应用完整单测 | `mvn test` | 2026-10-22，BUILD SUCCESS：288 项、0 失败/错误、140 项按环境开关跳过；非 MCP 的可选 MySQL 用例不在此次结果内 |
| MCP 定向单测 | `McpAuthorizationServiceTest`、`McpToolsTest`、`ParagraphDiffTest` | 6/6；涵盖授权 id 分离、损坏范围拒绝、元数据边界、分页越界、整数 `project_id`、正文版本定位、段落差异与试点 client 隔离 |
| 13317 专用 MySQL 集成 | `RUN_MCP_MYSQL_TESTS=true mvn -Dtest=McpMysqlTest test`，`TestInstanceGuard` 核验 UUID 与数据目录 | 2026-10-22，5/5；V24–V31 在专用库迁移通过；覆盖授权范围、撤权/会话退出/账号停用/恢复标识/过期、HTTP CSRF 与 Bearer、已保存报告/任务/diff、法规降级、审计、分页跨页无重漏与注入样式查询。测试实例已关闭；未访问 13316 业务库 |
| 桥构建与 SDK 客户端 | `mvn -Dmaven.repo.local=.runtime/maven-repo package`；`BridgeClientSmoke` | SDK 2.1.0 / Java 21 构建成功；替身客户端发现 6 工具，逐一调用均收到后端断连错误；仅验证协议/错误路径，不证明业务成功路径 |
| 原始 stdio JSON-RPC | 假凭证、未监听后端端口；initialize、tools/list、tools/call、stdin EOF | stdout 恰 3 行 JSON 消息，日志在 stderr；tools/list=6，断连返回 `MCP_BACKEND_UNAVAILABLE`，EOF 退出码 0 |
| 管理页脚本语法 | `node --check src/main/resources/static/mcp-admin.js` 与 `app.js` | 通过；未验证浏览器页面交互 |
| 主应用默认开关 | `application.yml` | M1/M2/M3 默认 false；仅专用 MySQL 测试环境临时启用 M1 |

### 未通过/未执行，不得据此宣称完成

1. Inspector 2.12.0 安装时 npm 依赖下载长时间未完成，已终止该安装；尚无 Inspector 工具发现/调用结果。真实主应用与桥端到端业务成功路径、第三方目标客户端、Windows 中文交互未实测；不能把 SDK 断连路径等同正式协议验收。
2. 专用库已验证部分权限、分页与审计路径，但 1 分钟 TTL 实时等待、密码重置 API、跨用户伪装、浏览器页面交互、真实 HTTP 成功路径、所有 6 工具在 Inspector 中逐项调用、模型/Search/Fetch 日志级零调用断言尚未完成。这些仍是 M1 验收缺口。
3. M2 的本机参考资料库、只读子进程与 V32，以及 M3 的提案状态机、人工确认页与 V33 尚未实现；不得开启 M2/M3 开关。按本文件阶段门槛，须先完成并验收 M1，再进入 M2/M3。
4. `docs/20-上线前执行总账.md` 的 P0.1–P0.3 仍列真实主体、处理依据、副本政策与权利归属待签收，故不能把本机 M1 开发验证视为 P0 商业放行；本轮仅使用受保护测试实例，不触碰真实合同或付费模型。待 P0 与 M1 验收门槛明确放行后再启动 M2/M3。
