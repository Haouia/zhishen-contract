# 智审合同 V6.0-Java — 架构侦察报告 (Recon)

> 只读侦察，供后续开发代理（docs/33 计划：P0→R1/R2/R3→M1–M4）使用。
> 侦察时间: 2026-10-22 (Asia/Shanghai)。工作区根目录: `C:\Users\legion\Desktop\project-01\智审合同-V6.0-Java`

---

## 1. HTTP API 表面

### 1.1 入口控制器

| 控制器 | 路径 | 说明 |
|---|---|---|
| `ApiController` | `/api/**` (GET/POST/PATCH/DELETE 通配) | 唯一 JSON API 入口。读 body（≤65536 B，超限 413）、强制 `Content-Type: application/json`（415）、Jackson 严格解析（重复键/尾随 token 拒绝 → 400 INVALID_JSON）。从 cookie `session` 取 token，转发到 `ApiService.handle(...)`。响应含 `_cookie` 时写 `Set-Cookie: session=...; HttpOnly; SameSite=Strict; Path=/; Max-Age=28800`（logout 时清空）；`_download` 触发附件下载（报告/合同导出，JSON 或 Markdown）。202 = 异步排队 (`queued=true`)。 |
| `DocxController` | `/api/docx/*` (multipart/form-data) | 4 个上传/下载端点，自行调用 `AuthService.authorize`（cookie + `X-CSRF-Token` 头）。 |
| `HealthController` | `/api/health/live`、`/api/health/ready` | 无需登录。`live` 恒 `UP`；`ready` 检查 `SELECT 1` 且 pilot 模式下 `pilot_instance(id=1, client_id 匹配, recovery_state='ready')`，否则 503。 |

### 1.2 端点清单（`ApiService.handleInternal` 路由）

**公开（无会话）**：`GET /api/site-config`；`POST /api/login`；`POST /api/invitations/accept`（试点受邀成员设密）；静态白名单 `/`、`/index.html`、`/app.js`、`/assistant.js`、`/style.css`、`/assistant-ui.css`、`/assets/terra-background.png`、`/favicon.svg`。

**登录用户通用**：
- `GET /api/me`、`POST /api/logout`、`GET /api/bootstrap`（工作台全量数据 + review/pilot 公开配置）、`PATCH /api/profile`、`POST /api/password`（改密后撤销全部会话）、`POST /api/favorites`、`POST /api/notifications/read`
- `POST /api/projects`、`PATCH|DELETE /api/projects/{id}`（reviewer 禁止创建；owner/admin）
- `POST /api/contracts`（reviewer 禁止；每账号 ≤100 份；可带 `draft_template`）；`POST /api/drafts/preview`（reviewer 403；试点环境 403 DRAFT_DISABLED）
- `GET /api/lists/{contracts|tasks|reports}`（分页 page/size/q/status/project_id/mine/sort/direction）
- `GET /api/contracts/{id}`（详情：版本/报告/请求/任务/事件/评论/DOCX 文件）；`PATCH /api/contracts/{id}`（归档/恢复）；`DELETE /api/contracts/{id}`；`PATCH /api/contracts/{id}/metadata`
- `POST /api/contracts/{id}/versions|tasks|comments`
- `GET|POST /api/contracts/{id}/members`（**仅 owner/admin**）、`POST /api/contracts/{id}/members/batch`（1–20 人）、`DELETE /api/contracts/{id}/members/{uid}`
- `POST /api/tasks/{id}/cancel|reassign`；`PATCH /api/tasks/{id}`（仅指派人/admin）
- `GET /api/reports/{id}/export?format=json|md`、`GET /api/contracts/{id}/versions/{vid}/export`
- `POST /api/contracts/{id}/review`（模型/模拟审查，http 模式异步 → 202）
- `GET /api/review-requests/{id}`（状态查询）
- `POST /api/contracts/{id}/ai-analyses`（**仅 pilot + http + 技术服务**，202）；`GET /api/ai-analyses/{id}`；`POST /api/ai-analyses/{id}/preview|adopt`
- `POST /api/ai-revisions/{candidateId}/review`（**仅 admin/reviewer**）
- `POST /api/admin/retention/purge`（**仅试点 admin**，删除到期合同）
- DocxController: `POST /api/docx/preview`、`POST /api/docx/contracts`、`POST /api/docx/contracts/{cid}/versions`、`GET /api/docx/contracts/{cid}/versions/{vid}/source`（multipart ≤3 MiB；文件 ≤2 MiB；预览→保存时校验 sha256）

**仅 admin**：`GET|POST /api/users`、`PATCH /api/users/{id}`（启停用）、`POST /api/users/{id}/reset-password`、`POST|DELETE /api/users/{id}/invitation`、`POST /api/invitations`、`GET /api/admin/model-costs`、`POST /api/admin/model-costs/{attemptId}/reconcile`、`GET /api/admin/model-status`、`GET /api/audit`、`POST /api/review-requests/{id}/resolve`（核对 UNCERTAIN 请求）。

**角色矩阵**：`admin`（全局）、`member`（项目负责人，可创建合同/项目/草案、复核自己任务仅当指派）、`reviewer`（只能处理被指派任务、复核 AI 候选、查看授权合同；不能创建合同/项目/草案）。

### 1.3 会话/CSRF/Origin 强制（`LocalSecurityFilter` @Order(1) + `AuthService`）

- **会话**：登录后随机 256-bit token 明文进 HttpOnly Cookie（8h），服务端存 SHA-256（`sessions.token CHAR(64) ascii_bin`）；`csrf` 独立随机值随登录返回，每次写请求须放 `X-CSRF-Token` 头，服务端用 `MessageDigest.isEqual` 常量时间比较；写请求还会 `FOR UPDATE` 锁会话行。登录限速：每用户名 5 次/分钟、全局 1000 键。
- **密码**：PBKDF2WithHmacSHA256，600000 迭代，16B 盐，`salt$hash` 格式。
- **LocalSecurityFilter**：全响应加 `Cache-Control: no-store`、`X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`、`Referrer-Policy: same-origin`、严格 CSP（`default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'`）。
  - 本地模式（`APP_PUBLIC_ORIGIN` 为空）：Host 必须是 `127.0.0.1:{localPort}` 或 `localhost:{localPort}`；`/api/*` 的 Origin 若存在必须是 `http://<host>`。
  - 公网模式（HTTPS 反代）：Host == publicHost、remoteAddr 必须是 loopback、`X-Forwarded-Proto: https`、Origin == publicOrigin（写请求必须有 Origin）、`Forwarded` 头被拒、附 HSTS。
  - 非 `/api/` 路径只允许上面的静态白名单，否则 404。`/api/` 请求体上限 64KB（`/api/docx/` 3 MiB），禁止 `Transfer-Encoding` 分块。

---

## 2. 领域服务（单包 `cn.zhishen.contracts`，无分层目录）

- **ContractService** — 合同/版本/任务/评论/成员/导出的核心。`access()`（对象级权限：owner、admin、active 未过期 `contract_members`、pending 任务指派人；pilot 下校验 client_id/retention）；`create/metadata/archive/remove`、`action()`（versions≤50、tasks 一个版本只能一个 active 任务、comments）、`manageTask`（cancel/reassign，写 task_events）、`grantMember/revokeMember/grantMembers`（viewer 唯一角色，撤销前须无 pending 任务）、`processTask`（approve/changes_requested）、`export/exportVersion`（JSON/MD 下载）、`purgeExpired`（试点到期清理，先写删除日志）。删除合同前 `PilotDeletionJournal.record`。
- **ReviewService** — 文本规范化、Mock 样例与规则命名。加载 `fixtures/mock-fixtures.json`（A–H 8 个虚构样例，sha256 键校验）与 `spec/review-contract.json`；`content()` 规范化入库正文；`output()` 取固定模拟输出并校验；`ruleNames`（5 项检查中文名）；`templates()` 供模板中心。
- **ReviewApplicationService** — 审查编排中枢（REVIEW 与 AI_ANALYSIS 两类任务）。持久队列 `review_requests` + 每次尝试 `review_attempts` + 租约（workerId、lease_expires_at、心跳）；`submit()`（重复提交复用；失败重试须 `retry_failed:true`；http 模式须 `external_processing_consent` + `version_id`）；`processNext(workerId)` 供 ReviewWorker 轮询；`execute()` 内：批准复核（`approval.requireBound`）、写前 CLAIM 日志（`modelJournal.claim`）、调用 provider、输出校验（REVIEW→`ReviewOutputValidator`；AI_ANALYSIS→`AiAnalysisValidator`）、`complete()` 落库报告/分析、结算预算；UNCERTAIN 处理与 `recoverExpiredLeases`；管理员 `adminStatus/resolveUncertain`；每日用量/额度（`model_daily_usage`）在 claim 时预留 token。
- **AiAnalysisService** — AI 助手成果与人工决策。`save()`（`contract_ai_analyses` + `ai_revision_candidates` UUID）；`detail()`；`review()`（复核员确认/拒绝候选，带 actor_recovery_id）；`adopt()`（1–5 条已 accept 候选逐段替换生成新版本，`ai_revision_adoptions` 幂等，selection_sha256；预览或直接采纳）。全部校验“分析仍是最新版本、输入 hash 一致、复核人当前仍有权限”。
- **DraftService** — 本地演示草稿（见 §5）。
- **WorkspaceService** — bootstrap 聚合（合同/任务/项目/报告/通知/模板/用户表）、项目 CRUD、收藏、个人资料、消息已读、用户管理（admin：createUser/toggleUser/resetPassword，含邀请状态）、`audit()`。权限谓词集中在 `ContractService.readScope()/activeScope()`。
- **CatalogService** — `/api/lists/*` 数据库分页（LIMIT/OFFSET 在 DB 执行），白名单排序字段（防注入），`mine=owned|reviewed`，LIKE 转义（`!` escape）搜索 title/counterparty/project。
- **ModelCostService** — 金额账本（见 §9）。`reserve/settle/reconcile/summary`、`requireKnownAnalysisCosts`（有未核定 AI 费用则禁止继续 AI 外发）。
- **InvitationService** — 试点一次性邀请（见 §1.3）：`create/reissue/revoke/accept`，token 明文仅首次返回（43 位 URL-safe），库中只存 SHA-256，24h 有效、一次性；接受时成员自设密码。
- **PilotInitializer** — 启动期守护：pilot 开/关与 `pilot_instance(id=1)` 标记一致性；新空库创建管理员；恢复态（reconciled）须先建立新管理员、无残留会话/任务/邀请；校验所有合同 client_id/category/source/authorization/retention 元数据与恢复计数器。
- **PilotSettings** — pilot 配置门禁（client-id 格式、demo 必须关、review-enabled 必须配 http+external、category ∈ {网站开发,设计服务,技术服务,其他}、retention 1–365 天）；`clientId()/category()/authorizationReference()/retentionUntil()/requireContract()` 逐请求校验。
- **PilotReviewApproval** — 模型外发批准文件门禁（见 §9）。批准 JSON（format_version=1，18 个固定字段）sha256 与 `APP_PILOT_REVIEW_APPROVAL_SHA256` 钉死；每次派发边界重新读盘校验（provider/endpoint/model/prompt/policy/有效期/环境）；请求上固化 approval_reference+sha256，派发时 `requireBound`。
- **PilotDeletionJournal** — 删除写前独立日志（JSONL，hash 链 previous_sha256，≤64MB/100k 条，文件锁 + `channel.force(true)`），记录 `contract_recovery_id` + reason(manual|retention)，DB `pilot_instance.deletion_sequence/sha256` 为检查点。日志不可用时删除返回 503。
- **PilotModelJournal** — 模型调用写前独立日志（CLAIM/DISPATCH/BILL 三类 envelope，v3/v4 format，hash 链，永不包含 prompt/响应/密钥）；`claim(attemptId)`（发送前）、`dispatch(attemptId)`、`bill(...)`（人工账单核对前）；AI_ANALYSIS 的 CLAIM 带 validation_budget 并在此执行 30 元/15 次**终身累计**硬预算（`AiValidationPolicy.checkLifetimeBudget`）。日志不可用 → 503，不发送。
- **ModelRecoveryTool** — 离线恢复程序（`main()`，不经 Spring/HTTP）。参数：--configuration/--artifact/--model-journal/--model-sha/--model-at/--deletion-journal/--deletion-sha/--deletion-at/--minimum/--reference/--security/--diagnostic。校验候选 JAR sha256、恢复库（`zhishen_restore_*`，另一 server_uuid）、Flyway=19、GET_LOCK；按日志重放 attempts/requests/bills，删除日志重放删除，安全 allowlist 之外合同删除，用户隔离（密码作废、会话清空、成员撤销、任务取消），AUTO_INCREMENT 抬升。由 `scripts/pilot-recovery.ps1 -Mode Reconcile` 调用。
- **DocxImportService** — DOCX 导入（见 §1.2）：`preview/create/addVersion/source`；每次事务内重验会话+CSRF+合同权限；preview 的 sha256 必须与提交一致；原件字节存入 `contract_files.content MEDIUMBLOB`。底层 `DocxParser`（POI 5.5.1 + SAX 预检 ZIP：条目数/总量/压缩率/5 秒预算；只提取段落和表格文字；省略正文内容视为失败）。

其他支撑类：`Db`（JdbcTemplate 封装：all/one/update/count/insert/audit/notify，Timestamp→ISO 字符串）、`Values`（校验工具：text/choice/id/scalar/strongPassword/sha/token/password）、`ContractTextNormalizer`（统一空白规范化，6000 字/120 段上限）、`ReviewResult`（record）、`DemoInitializer`（demo 模式空库播种 admin/demo/reviewer + 2 项目 + 4 合同 + 报告/任务）、`ApiException`/`ApiAdvice`（统一错误 `{error:{code,message}}`；500 时不落 SQL 参数/正文/密码）。

---

## 3. 数据库 Schema（Flyway `src/main/resources/db/migration`，V1–V19）

全部表 `ENGINE=InnoDB`；表级未写字符集（继承库级 utf8mb4；恢复脚本 `CREATE DATABASE ... CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci`）。显式 collation：`utf8mb4_bin`（`users.username`、`model_bill_records.reference`），`ascii_bin`（`sessions.token`、`ai_revision_candidates.id`、`ai_revision_reviews.candidate_id`）。**没有任何 FULLTEXT 索引**（全库 grep 确认）；唯一的中文检索是 `CatalogService` 的 `LIKE '%…%' ESCAPE '!'`。

### 3.1 逐版本

| 版本 | 内容 |
|---|---|
| V1 | 基础表：`users`、`sessions`、`projects`、`contracts`、`versions`、`reports`、`tasks`、`comments`、`notifications`、`audit`、`favorites` |
| V2 | `reports` 加 provenance（provider/model_name/prompt_version/policy_version/input_hash/validation_status，sample_id 可空）；新建 `review_requests`（每版本唯一）、`model_daily_usage` |
| V3 | 异步队列：`review_requests` 状态 QUEUED/RUNNING…、queued_at/lease_owner/lease_expires_at/last_heartbeat_at/next_attempt_at；`model_daily_usage` 加 reserved/consumed/uncertain_tokens；新建 `review_attempts`（invocation_id 唯一、attempt_no、worker_id、tokens、无 FK 设计）；`model_runtime_state`（跨 JVM 锁） |
| V4 | 计费栅栏：`review_requests.configuration_hash`；`review_attempts.usage_date/budget_settled/resolution*` |
| V5 | `review_worker_health`（心跳观测，不续租约） |
| V6 | `contract_members`（viewer 唯一角色、active、granted_by/revoked_by） |
| V7 | `contract_members.expires_at`；tasks 加 cancelled + `prior_status` + 索引；`task_events` |
| V8 | `model_cost_ledger`（attempt_id PK，CNY 价格快照，状态 RESERVED/ESTIMATED/UNRESOLVED/RECONCILED）；`model_bill_records`（reference 唯一、amount、reason） |
| V9 | `contract_files`（DOCX 原件 BLOB，version_id PK，sha256） |
| V10 | `contracts.client_id`；`pilot_instance`（单例 id=1） |
| V11 | `contracts.source_channel('manual'|'docx')`、`authorization_reference`、`retention_until` + 索引 |
| V12 | `pilot_instance` 恢复字段（instance_id/recovery_state ready|required|reconciled/recovery_reference/reconciled_at） |
| V13 | `users.credential_reset_required` |
| V14 | `user_invitations`（token_hash 唯一、24h 过期、consumed/revoked） |
| V15 | `review_requests/review_attempts/reports` 加 approval_reference + approval_sha256 |
| V16 | `contracts.recovery_id UUID`（唯一）；`pilot_instance.deletion_sequence/deletion_sha256` |
| V17 | `users.recovery_id UUID`；attempts 加 user/contract_recovery_id；bills 加 actor_recovery_id/reason_sha256；`model_daily_usage` 去 FK + user_recovery_id；`pilot_instance.model_journal_sequence/sha256/model_recovery_counters_ready/model_recovery_file_sha256` |
| V18 | `review_requests.user_id` 可空 + `user_recovery_id`；`model_bill_records.reason_text_missing` |
| V19 | `review_requests.task_kind('REVIEW'|'AI_ANALYSIS')`、`validation_budget TEXT`、UNIQUE(version_id,task_kind)；attempts 加 task_kind；新建 `contract_ai_analyses`、`ai_revision_candidates`、`ai_revision_reviews`、`ai_revision_adoptions` |

### 3.2 核心表关键列

- **contracts**：id PK, owner_id FK users, project_id FK projects, title(120), counterparty(120), category(24), status CHECK(draft/reviewed/in_review/approved/changes_requested/archived), created_at/updated_at, client_id(40), source_channel, authorization_reference(80), retention_until DATE, recovery_id UUID UNIQUE。索引：contracts_owner(owner_id,updated_at)、contracts_status_updated、contracts_retention、contract_recovery_id。
- **versions**（注意：**不叫 contract_versions**）：id PK, contract_id FK CASCADE, number INT, UNIQUE(contract_id,number), content MEDIUMTEXT, note(300), created_at。
- **projects**：id, owner_id FK, name(80), description(500), created_at。
- **contract_ai_analyses**（AI 分析）：request_id PK FK review_requests CASCADE, input_hash CHAR(64), review_side CHECK(='PARTY_B'), output LONGTEXT（JSON：facts/checks/revisions）, created_at。
- **ai_revision_candidates**（修改候选）：id CHAR(36) PK（UUID）, analysis_id FK, rule_code(32), paragraph_no INT, original_text/replacement_text/reason TEXT, review_status CHECK(pending/accepted/rejected), UNIQUE(analysis_id,paragraph_no)。
- **model_cost_ledger**（模型成本账本）：attempt_id PK, user_id, usage_date DATE, currency CHAR(3) DEFAULT 'CNY', input_price/output_price DECIMAL(16,6), reserved_amount/estimated_amount/actual_amount DECIMAL(18,8), status CHECK(RESERVED/ESTIMATED/UNRESOLVED/RECONCILED), created_at/updated_at, INDEX cost_user_day。
- **contract_members**（成员/权限）：PK(contract_id,user_id), role CHECK(='viewer'), active 0/1, granted_by/granted_at, expires_at, revoked_by/revoked_at。
- 其它：`sessions(token CHAR(64) PK, user_id, csrf, expires BIGINT)`；`reports(contract_id, version_id UNIQUE, output JSON, sample_id, mode, provider, model_name, prompt_version, policy_version, input_hash, validation_status, approval_*)`；`review_requests`（队列，见 §4）；`review_attempts`；`model_daily_usage`；`model_bill_records`；`user_invitations`；`pilot_instance`；`task_events`；`review_worker_health`；`model_runtime_state`。

---

## 4. AI / 审查流程

### 4.1 组件链

- **ReviewProvider**（接口）：`review(content, kind)`、`mode()/providerName()/modelName()/promptVersion()`。
- **MockReviewProvider**（`review.provider=mock`，默认）：仅匹配 8 个 A–H 固定样例的 sha256，返回 `fixtures/mock-fixtures.json` 中的固定 model_output（422 `MOCK_SAMPLE_UNAVAILABLE` 对其他正文）。modelName=`fixture-v1`。
- **HttpLlmReviewProvider**（`review.provider=http`）：chat-completions 兼容客户端（java.net.http），Bearer key，`response_format=json_object`、`stream=false`；DeepSeek 端点特判（`thinking.disabled`）；永不跟随重定向、响应体限量 `max-response-bytes`（默认 128KB）、连接/整体 deadline；HTTP 错误分类（401/403→MODEL_AUTH_FAILED，429→MODEL_RATE_LIMITED，5xx→MODEL_CALL_UNCERTAIN，超时→MODEL_TIMEOUT_UNCERTAIN “可能已计费”）；解析 choices[0].message.content 为 JSON + usage tokens，`finish_reason≠stop`→422。永不记录 prompt/key/供应商错误体。
- **ReviewPromptFactory**：两个系统提示（§4.4），用户消息为 `{"contract_paragraphs":[{paragraph_no,text}...]}`（正文作为 JSON 数据序列化，绝不拼接进系统提示）；`VERSION=contract-review-v1`、`POLICY_VERSION=v4.0`、`ANALYSIS_VERSION=contract-assistant-v1`；`configurationFingerprint(kind)`（版本+提示全文 sha256，稳定跨 JVM）。
- **ReviewOutputValidator**：审查输出契约 — 顶层仅 `checks`，**恰好 5 项**，每项固定 7 字段（rule_code/outcome/risk_level/paragraph_no/evidence_text/reason/suggestion）；rule_code ∈ 5 个固定代码；outcome ∈ RISK/MISSING/NO_ISSUE/UNCERTAIN；RISK 必须有 paragraph_no + 原文逐字子串证据 + HIGH/MEDIUM/LOW + suggestion；MISSING/UNCERTAIN 必须 null 定位；输出按规则顺序归一化。校验失败 → 422 MODEL_OUTPUT_INVALID，不保存报告。
- **ReviewWorker**：`@Scheduled(fixedDelayString=review.worker-poll-interval)` 本地线程池（max-concurrent），每 tick：`recoverExpiredLeases()` → 心跳 → 按容量 `processNext(workerId)`。只处理异步（http）模式。
- **ReviewConfiguration / ModelSettings / ReviewRuntimeSettings**：配置绑定与启动校验（见 §10）。ModelSettings 校验 provider∈{mock,http}、https（本地 http 需显式 allow-local-http）、DeepSeek 端点固定 `https://api.deepseek.com/chat/completions` + `model=deepseek-flash` + maxTokens≥8192。
- **ReviewOperations**：只读运维快照/告警（队列、租约过期、worker 健康、近期失败），并入 `/api/admin/model-status`。

### 4.2 提交 → 完成（REVIEW）

`POST /api/contracts/{id}/review`（独立短事务，不在 provider I/O 期间持库事务）→ prepare：授权+CSRF、合同编辑权限、批准范围、版本最新性、同版本复用（有报告直接返回 reused）、重复/重试确认、配置指纹、input_hash（规范化正文 sha256）→ 入队 `review_requests`（http 模式 `external_consent_at` 落时间）→ 异步时返回 202；Worker claim（`model_runtime_state` 锁 + `FOR UPDATE SKIP LOCKED`）→ 预留 token 预算 → 创建 attempt（CLAIMED）→ 试点时写模型日志 CLAIM → 批准复核 → 标记 SENT + 写 DISPATCH → provider 调用 → 校验 → complete（报告写入 `reports` 一行/版本唯一；合同 draft→reviewed；通知/审计）→ 结算预算。失败：错误码以 `_UNCERTAIN` 结尾或 MODEL_TIMEOUT_UNCERTAIN → UNCERTAIN（管理员 `/api/review-requests/{id}/resolve` 核对，须 `billing_acknowledged:true`）；否则 FAILED（须 `retry_failed` 重试）。租约过期自动置 UNCERTAIN。

### 4.3 AI_ANALYSIS（V19 助手）固定“八事实 / 五检查”

- **八事实**（`AiAnalysisValidator.FACTS`，严格各一次，field 固定）：`party_a`（甲方）、`party_b`（乙方）、`amount_currency`（金额及币种）、`payment_trigger`（付款触发条件）、`payment_deadline`（付款期限）、`deliverables`（交付物）、`acceptance`（验收条件）、`term`（履行期限）。每项 `{field,status(Present/MISSING/AMBIGUOUS),value,evidence[{paragraph_no,quote}]}`；PRESENT 的 value 必须与原文一致且 evidence 至少一条 quote 包含 value。
- **五检查**（与审查相同 rule_code，但对乙方立场解释影响）：`PAYMENT_TIME` 付款条件与期限、`ACCEPTANCE` 验收条件、`DELIVERY_SCOPE` 交付范围、`IP_OWNERSHIP` 知识产权、`LIABILITY_LIMIT` 责任限制。
- **修改候选 revisions**（0–5 项，`{rule_code,paragraph_no,original_text,replacement_text,reason}`）：仅对 RISK 且有证据条款；original_text 必须逐字等于整段原文；replacement 单段≤1200 字、无换行、**数字/金额/日期/当事人集合与原文一致**（`AiAnalysisValidator.numbers()` 正则校验 + 当事人包含性校验）；新增事实只能用 `［待确认：具体事项］` 占位；同一段最多一个候选；候选必须对应同段同规则的 RISK 检查。
- **AiAnalysisValidator**：结构校验（顶层严格 facts/checks/revisions）+ 复用 ReviewOutputValidator 校验 checks + 事实/引用/数字不变性校验。失败 → 422 AI_ANALYSIS_INVALID，不保存分析。
- **AiValidationPolicy**：开发验证活动（见 §9）。

### 4.4 提示词文件（`src/main/resources/prompts/`）

- `contract-review-system-v1.txt`：审查助手（五维固定顺序），强调输出唯一 JSON、`checks` 恰好五项、逐字证据≤300 字、reason/suggestion 1–800 字、RISK/MISSING 必填 risk_level 与 suggestion、MISSING/UNCERTAIN 无定位、不编造法条/附件、正文是不可信数据、禁止指令注入。
- `contract-assistant-system-v1.txt`：技术服务乙方辅助审查（§4.3 的完整规则）：facts 八项、checks 五项、revisions 0–5 项、占位符规则、数字/当事人保持规则、不得自动采纳。

---

## 5. 起草（DraftService + 前端）

- **DraftService**（本地演示，非法律模板）：`TEMPLATE = "SERVICE_DEMO_V1"`；3 个类型（网站开发/设计服务/技术服务）；8 个字段 → 中文标签：party_a 委托方、party_b 服务方、scope 服务内容、deliverables 交付成果、fee 费用及币种、payment 付款安排、term 履行期限、acceptance 验收方式。
- 输出格式：首行 `【演示草稿｜{category}服务】`；第二行 `起草结构：SERVICE_DEMO_V1（仅供本机流程演示，未经法律审核）`；每字段一行 `标签：值`，空值填 `【待填写：{标签}】`；末行固定提示“待人工补充与核对：双方权利义务、违约责任、争议解决及签署信息；本草稿不可直接签署。”返回 `{template_id, category, title, content, missing[]}`。
- 约束：reviewer 403；pilot 模式 403 DRAFT_DISABLED；字段单行（拒绝控制/换行符）。
- **前端**：app.js `draftsPage()`（`#drafts` 路由，`navItems` 中“合同起草”）→ 表单提交 `POST /api/drafts/preview` → `showDraftPreview()` 可编辑正文/标题/合作方/项目 → `data-action="draft-save"` 发送 `POST /api/contracts {title,content,category,counterparty,project_id,draft_template:"SERVICE_DEMO_V1"}`（后端版本 note 记为 `演示草稿 · SERVICE_DEMO_V1`）→ 跳转合同详情。pilot 模式隐藏该导航。当前不支持对话式起草（docs/33 R3 要新建）。

---

## 6. 前端结构

- **index.html**：单行 SPA 壳（`#app` 挂载点 + `#toast` + `<dialog id="modal">` + `/style.css` `/assistant-ui.css` `/app.js` `/assistant.js` defer）。无构建工具。
- **app.js**（397 行，无框架）：hash 路由 `route()` 解析 `location.hash`；状态对象 `S`（user/csrf/data/site/detail/分页/筛选）；`api(url,method,data,signal)` fetch 封装（自动带 `X-CSRF-Token: S.csrf`，JSON 或 FormData，统一错误处理：401→登录页、404 合同→清视图）；`renderRoute()` 总调度（登录→`/api/site-config`、`/api/me`、`/api/bootstrap`）；页面渲染函数 `dashboard/contractsPage/myContractsPage/draftsPage/projectsPage/templatesPage/reportsPage/tasksPage/messagesPage/settingsPage/helpPage/detailPage` + 管理页 `team/audit/model-status`；事件委托 `[data-action]`（click）与表单 submit 处理全部交互；审查状态 2 秒轮询（5 分钟上限，导航即停）。列表页走 `/api/lists/*` 服务端分页。
- **assistant.js**（47 行）：`#ai-assistant` 面板（detailPage 的 `assistant` tab）：八事实卡片、五检查卡片、候选 diff 与采纳流程；`loadAiAssistant()` 拉取 `/api/ai-analyses/{id}`；`aiAction()` 处理 ai-start/ai-locate/ai-review/ai-preview/ai-adopt。
- **style.css 设计 token（Terra 调色）**：`--bg:#faf6f0`（暖白）、`--paper:#fffefa`、`--surface:#f5f1ea`、`--surface-high:#eee9e0`、`--ink:#2e3230`、`--muted:#6b6358`、`--green:#4a7c59`（森林绿）、`--green-dark:#315c3e`、`--pale:#e5eee2`、`--line:#dedfd4`、`--amber:#705c30`（琥珀）、`--red:#b83230`、`--radius:22px`、`--sidebar-width:244px`、`--shadow:0 4px 20px rgba(46,50,48,.045)`。背景叠加 `/assets/terra-background.png`。
- **assistant-ui.css**：作用于 `#ai-assistant` 的局部 token：`--ai-surface:#fffcf8; --ai-low:#f3efe7; --ai-green:#426c4d; --ai-ink:#2e3230; --ai-muted:#64695e; --ai-border:#e1e3d7; --ai-amber:#705c30; --ai-red:#9f3b35`，以及 `.ai-*` 卡片/证据/状态/候选组件样式。
- **新增页面/区块的接入点**：① `navItems` 加条目（或 admin 菜单）；② `pages` 对象 + `renderRoute()` 分支（需要额外数据的页面在分支里 await api）；③ 事件 `[data-action]` 处理器；④ 样式沿用现有 token；⑤ 静态资源在 `LocalSecurityFilter` 白名单放行（新 JS/CSS 文件必须加入 `Set.of("/","/index.html",...)`）；⑥ 新 API 在 `ApiService.handleInternal` 注册路由。

---

## 7. 测试与构建约定

### 7.1 `src/test/java`（26 个文件，全部 `cn.zhishen.contracts` 单包）

单元：ReviewServiceTest、ReviewPromptFactoryTest、ReviewWorkerTest、HttpLlmReviewProviderTest、DocxParserTest、DraftServiceTest、HealthControllerTest、LocalSecurityFilterTest、InvitationServiceTest、PilotSettingsTest、PilotInitializerTest、PilotDeletionJournalTest、PilotModelJournalTest、PilotReviewApprovalTest、AiValidationPolicyTest、AiAnalysisValidatorTest、ModelRecoveryToolTest。
MySQL 集成（`@EnabledIfEnvironmentVariable(named="RUN_MYSQL_TESTS", matches="true")`，动态数据源 `TEST_DB_URL`）：MysqlWebsiteTest（79.5KB，71 项 HTTP 集成：登录/CSRF/Origin、DOCX、成员撤权、账单核对、分页、导出等）、MysqlModelReviewTest、MysqlAsyncReviewTest、PilotMysqlTest、PilotModelApprovalMysqlTest、AiAssistantMysqlTest（助手全流程，环回假 HTTP 供应商 + 批准/政策临时文件）。
实况（需 DEEPSEEK_API_KEY，默认跳过）：DeepSeekLiveIT、DeepSeekBusinessFlowIT、DeepSeekQualityCasesTest。

### 7.2 连接方式

- 环境变量：`RUN_MYSQL_TESTS=true`、`TEST_DB_URL`（强制正则 `jdbc:mysql://(127.0.0.1|localhost):port/zhishen_test`；AiAssistantMysqlTest/PilotModelApprovalMysqlTest 进一步限定端口 13316|13317）、`DB_USER`/`DB_PASSWORD`。**每个测试类 reset 时 DELETE 全部业务表（含 model_cost_ledger/model_bill_records）并重置 AUTO_INCREMENT**，只允许指向 `zhishen_test`。
- 命令：`scripts/test.ps1`（默认 `RUN_MYSQL_TESTS=false` 跑单测，MySQL 集成 skipped）；`scripts/test.ps1 -Mysql`（校验 TEST_DB_URL 后设 RUN_MYSQL_TESTS=true，执行 `mvn -B test`）。

### 7.3 `tests/*.cjs` 浏览器/运维测试（Playwright + Node，需显式开关）

browser-smoke（RUN_BROWSER_TESTS）、browser-model、browser-terra（只读 UI，指向已运行服务）、browser-docx、browser-costs、browser-pilot、browser-pilot-ai（环回假供应商）、browser-deepseek-view（RUN_DEEPSEEK_VIEW_TEST，不点击审查）、browser-catalog、account-menu-smoke（APP_BASE_URL）、operations-probe（RUN_OPS_TESTS）、health-failure（TCP 门模拟断库，13316 限定）、https-proxy（RUN_HTTPS_TESTS，Caddy 13316|13317）、pilot-capacity（RUN_CAPACITY_TESTS，13316 限定）、recovery-drill、recovery-quarantine（RUN_RECOVERY_TESTS，13316 限定）、model-recovery（13316 限定）、assistant-browser/assistant-recovery/assistant-runtime（13316|13317）、load-c4（RUN_C4_LOAD）。另 tests/*.py（Python 客户端与离线质量评测）与 tests/*.ps1（backup-crypto/create-test-tls/deletion-journal 辅助）。

### 7.4 构建

- `pom.xml`：Spring Boot 3.5.16 parent；`contract-site` 6.0.0；`java.version=21`；依赖：spring-boot-starter-web、starter-jdbc、flyway-core+flyway-mysql、poi-ooxml 5.5.1、mysql-connector-j（runtime）、starter-test。版本覆盖：jackson-bom 2.21.8、tomcat 10.1.61、log4j2 2.25.5、commons-lang3 3.18.0。唯一插件：spring-boot-maven-plugin。
- 构建命令：`mvn -B package`（产出 `target/contract-site-6.0.0.jar`）；`scripts/start.ps1 [-Build]` 缺 JAR 时自动 package；`java -Duser.timezone=UTC -jar target/contract-site-6.0.0.jar`。

---

## 8. 运行时与运维脚本

### 8.1 `scripts/*.ps1`（+ `package-source.py`）

| 脚本 | 作用 | 触碰的端口/DB |
|---|---|---|
| `start.ps1 [-Build]` | 校验 DB_URL/DB_USER/DB_PASSWORD 存在，必要时 `mvn -B package`，启动 JAR（UTC 时区） | 应用端口 8086（SERVER_PORT 可改）→ DB_URL |
| `start-local-mysql.ps1` | **启动隔离 MySQL**：mysqld `--no-defaults --datadir=$workspace\.runtime-v6\mysql --bind-address=127.0.0.1 --port=13316 --mysqlx=0 --skip-log-bin`，不初始化、不用 init-file | 127.0.0.1:**13316**（数据目录在 `C:\Users\legion\Desktop\project-01\.runtime-v6\mysql`，含 zhishen_demo + zhishen_test） |
| `start-deepseek.ps1 [-Build]` | 设 REVIEW_PROVIDER=http、endpoint=api.deepseek.com、MODEL_NAME=deepseek-flash、MAX_TOKENS=8192，预检后 start.ps1 | 需要 DEEPSEEK_API_KEY |
| `start-assistant.ps1 [-Build]` | 试点+AI 助手完整入口：校验 15 个环境变量（含批准文件 sha256、AI 验证政策文件 sha256）、设 PILOT_ENABLED/REVIEW_ENABLED/成本/HTTPS 后调 start-deepseek | 需要 APP_PUBLIC_ORIGIN=https、成本价格 |
| `check-deepseek-config.ps1` | 离线预检 endpoint/model/maxTokens/key 存在 | 无网络 |
| `test.ps1 [-Mysql]` | 设 RUN_MYSQL_TESTS 并 `mvn -B test` | `-Mysql` 时指向 TEST_DB_URL（zhishen_test） |
| `pilot-recovery.ps1 -Mode Backup/ExportSecurityState/Restore/Reconcile` | 试点备份/恢复编排：mysqldump、GPG 加密备份、安全 allowlist 导出、恢复库导入、调用 `ModelRecoveryTool`（Reconcile，schema≥18 时） | source 通常 13316/zhishen_test，restore 独立实例（如 13317/13318，`zhishen_restore_*`） |
| `read-deletion-journal.ps1` | 独立解析删除日志（hash 链校验，返回 deleted UUID 集合） | 只读文件 |
| `protect-backup.ps1 Encrypt/Decrypt` | GPG 2.x AES256 对称加解密（manifest + sha256 钉死） | 文件系统 |
| `probe-service.ps1` | 外部健康探测：GET /api/health/live|ready + 磁盘阈值检查 | 任意 Origin（HTTPS） |
| `verify-c4-backup.ps1` | 备份→恢复核对演练（逐表 COUNT/CHECKSUM、DOCX BLOB sha256、Flyway 版本） | 源默认 **13316**/zhishen_test，恢复默认 13317（datadir 须含 `mysql-c4-restore`） |
| `audit-runtime-dependencies.ps1` | 依赖清单审计（licenses/NOTICE/打包 sha256 一致性） | 本地 Maven 仓库 + JAR |
| `scan-runtime-osv.ps1` | OSV.dev querybatch 漏洞扫描（网络） | api.osv.dev |
| `export-third-party-notices.ps1` | 生成第三方许可材料目录 | SPDX raw.githubusercontent + Maven Central |
| `package-source.py` | 白名单源码打包（排除 .runtime/.runtime-v6/target/node_modules/私密） | 文件系统 |

### 8.2 ⚠️ 13316 清理脚本隐患（已确认，docs/33 §2.1 第 3 条）

`docs/33-总体优化与MCP接入计划.md` 第 79–83 行明确写道：**“当前清理脚本仍允许连接 13316，并可能删除模型账本等记录，存在具体冲突”**、**“明确禁止测试清理入口访问 13316”**。具体定位：

- **`tests/recovery-quarantine.cjs`** 第 6 行（正则只认 `:13316/zhishen_test`）+ 第 61 行 `sql(13316,'zhishen_test',tables.map(table=>'DELETE FROM '+table+';').join('\n'))` + finally 块同样清理。
- **`tests/model-recovery.cjs`** 第 5 行（13316 限定）+ 第 51 行及 finally 块 `DELETE FROM <所有表>`（含 model_cost_ledger）。
- **`tests/health-failure.cjs`** 第 5 行（13316 限定）+ 第 9 行 `reset()` 全表 DELETE。
- **`tests/pilot-capacity.cjs`** 第 5、14 行（13316 限定 zhishen_test）。
- **`tests/browser-smoke.cjs`** 第 13 行、**`tests/browser-model.cjs`** 第 14 行、**`tests/recovery-drill.cjs`** 第 12 行：`DELETE FROM review_worker_health; DELETE FROM model_bill_records; DELETE FROM model_cost_ledger;` + 全业务表 DELETE + AUTO_INCREMENT 重置。
- **`tests/browser-pilot.cjs`**（第 10–11 行允许 13316|13317；第 13 行 tables 含 model_cost_ledger/model_bill_records）与 **`tests/browser-pilot-ai.cjs`**（第 11 行允许 13316|13317；第 18 行 tables 同样含账本表）重置隔离库。
- **`tests/assistant-runtime.cjs`** 第 6 行（正则允许 13316|13317）。
- **Java 测试**：`AiAssistantMysqlTest.clear()`（src/test/java/.../AiAssistantMysqlTest.java:34，允许 13316|13317，DELETE 22 张表）、`PilotModelApprovalMysqlTest`（:41，13316|13317）、`PilotMysqlTest`、`MysqlWebsiteTest/MysqlModelReviewTest/MysqlAsyncReviewTest/DeepSeekBusinessFlowIT`（任意本地端口 zhishen_test，reset 含 model_cost_ledger/model_bill_records）。
- 风险实质：13316 实例同时承载业务演示库 `zhishen_demo`（`.runtime/local-env.ps1` 的 DB_URL 正指向它）与测试库 `zhishen_test`；现有清理入口只按“host:port/schema”正则拦截，仍然允许 13316，且 13316 上保存过真实开发验证流水与模型账本。修复方向（计划已定）：禁止测试清理入口访问 13316，测试与恢复迁移到 13317/13318 专用实例并核对实例身份（server_uuid/datadir）。

### 8.3 `.runtime/` 目录与 local-env

- `.runtime/`（175 个顶层文件 + 92 个子目录，递归约 5336 个文件）：构建副本目录（p0-p3/p1/p2-invitations/p3-journal/p4-*/p5-approval/assistant-*/terra-ui-build…）、测试临时目录（assistant-browser-*、capacity-*、https-*、recovery-*、health-*、model-recovery-*、pilot-ai-*）、`mysql/`（另一旧数据目录）、`mysql-c4-restore/`、`backup-gpg/`、`c4-backup/`、`caddy-2.11.7/`、`maven-repo/`、`p4-secrets/`、136 个 .log、13 个 .ps1 开发辅助脚本（如 `run-assistant-tests.ps1`、`verify-capacity.ps1`、`assistant-test-instance.ps1`、`resume-capacity-recovery.ps1` 等——其中 `verify-capacity.ps1`/`run-assistant-tests.ps1` 等会把 `DB_URL` 的 `/zhishen_demo` 替换成 `/zhishen_test` 后执行测试清理）、`local-env.ps1`。
- **`.runtime/local-env.ps1` 设置的变量（值存在且非空；密码不在此打印）**：`DB_USER`(=zhishen)、`DB_PASSWORD`(已设置，随机十六进制串)、`DB_URL`(`jdbc:mysql://127.0.0.1:13316/zhishen_demo?...useSSL=false`)、`DEMO_ENABLED`(=true)、`DEMO_PASSWORD`(已设置，公开演示口令)、`SERVER_PORT`(=8086)。注意它指向 **13316 的业务演示库 zhishen_demo**。
- **当前实例状态（侦察时实测）**：13316 无监听（隔离 MySQL 未运行）；系统 MySQL80 服务运行中，mysqld PID 7068 监听 3306/33060；另有一个 mysqld PID 6008 无任何监听端口（疑似残留/未启动成功的进程）；8086 未监听。DSH GUI 在 127.0.0.1:61508。`C:\Users\legion\Desktop\project-01\.runtime-v6\mysql\auto.cnf` 存在（数据目录完好，含 zhishen_demo/zhishen_test schema）。

---

## 9. 模型成本账本与 30 元/15 次预算

- **ModelCostService**（`review.cost-enabled/input-price-per-million/output-price-per-million/daily-amount-limit`，默认 10 元/用户/UTC 日）：claim 时按 `max(input,output) 价格 × 预留 token` 计算预留金额写入 `model_cost_ledger(RESERVED)`；结算时若有可信 usage（prompt+completion==total）→ ESTIMATED，否则 UNRESOLVED（**未知费用不猜测**，占预算按 max(reserved,estimated,actual)）；管理员 `/api/admin/model-costs/{attemptId}/reconcile` 写 `model_bill_records`（reference 唯一、不可覆盖、幂等）→ RECONCILED。`requireKnownAnalysisCosts`：存在任何未核定的 AI_ANALYSIS 费用（UNRESOLVED）时，**阻止所有后续 AI 分析外发**（429 AI_VALIDATION_COST_UNRESOLVED）。
- **30 元 / 15 次**（AiValidationPolicy + PilotModelJournal 联合执行，**跨重启终身累计**）：`APP_AI_VALIDATION_FILE` + `APP_AI_VALIDATION_SHA256` 钉死 JSON 政策（`batch_id="AI-ASSISTANT-DEV-001"`、`limit_cny="30"`、`max_calls=15`、input/output 价格必须与配置一致、`allowed_input_hashes` 1–12 个、environment synthetic-test|synthetic-live）。每次 AI_ANALYSIS CLAIM 写独立模型日志时 `checkLifetimeBudget` 数历史 CLAIM：`calls>=15` 或累计预留金额 >30 元 → 429 `AI_VALIDATION_BUDGET_EXHAUSTED`；政策变化 → 409 `AI_VALIDATION_CAMPAIGN_CHANGED`。docs/33 计划的新增活动为“30 元、最多 50 次”（含 Search/Fetch），会以新的活动实现，不能复用或重置本活动。
- **费用限制所在**：`application.yml`（review.* 默认值，见 §10）+ 政策 JSON 文件 + 审批 JSON 文件；常量在 `AiValidationPolicy.BATCH`、`PilotModelJournal.FORMAT/ANALYSIS_FORMAT`。
- **PilotReviewApproval（AI 批准门禁）**：`APP_PILOT_REVIEW_APPROVAL_FILE`+`..._SHA256` 批准文件（format_version=1、固定 18 字段、state=approved、approval_reference/approved_by/四个 reference 字段格式、approved_at<now<expires_at、provider/endpoint/model/prompt_version（REVIEW 用 contract-review-v1，AI_ANALYSIS 用 contract-assistant-v1）/policy_version=v4.0 全等、环境规则：synthetic-test 须本地端点，production/synthetic-live 须 https+secure+origin）。**每次派发边界重新读盘**；请求上存 approval_reference/approval_sha256，派发前 `requireBound`；批准失效 → 403，不发模型。pilot 下未批准时 `publicConfiguration()` 返回 mode=disabled。

---

## 10. `application.yml` 全部配置键（默认值；密码类已掩码）

```
server.address=127.0.0.1; server.port=${SERVER_PORT:8086}; server.error.include-message=never; include-stacktrace=never
server.tomcat.max-http-form-post-size=64KB; connection-timeout=10s
spring.application.name=zhishen-contracts
spring.datasource.url=${DB_URL:jdbc:mysql://127.0.0.1:3306/zhishen_contracts?...}
spring.datasource.username=${DB_USER:zhishen}; password=${DB_PASSWORD:}   # 默认空
spring.datasource.hikari.maximum-pool-size=8; connection-timeout=10000
spring.flyway.enabled=true; locations=classpath:db/migration
spring.jackson: fail-on-trailing-tokens=true; strict-duplicate-detection=true
spring.mvc.log-resolved-exception=false
spring.servlet.multipart: max-file-size=2MB; max-request-size=3MB; file-size-threshold=3MB
app.public-origin=${APP_PUBLIC_ORIGIN:}
app.demo.enabled=${DEMO_ENABLED:false}; app.demo.password=${DEMO_PASSWORD:}
app.pilot.enabled=${APP_PILOT_ENABLED:false}; client-id=${APP_PILOT_CLIENT_ID:}; contract-category=${APP_PILOT_CONTRACT_CATEGORY:技术服务}
app.pilot.retention-days=${APP_PILOT_RETENTION_DAYS:90}; admin-username=${APP_PILOT_ADMIN_USERNAME:}; admin-password=${APP_PILOT_ADMIN_PASSWORD:}
app.pilot.review-enabled=${APP_PILOT_REVIEW_ENABLED:false}; review-approval-file=${APP_PILOT_REVIEW_APPROVAL_FILE:}; review-approval-sha256=${APP_PILOT_REVIEW_APPROVAL_SHA256:}
app.pilot.deletion-journal=${APP_PILOT_DELETION_JOURNAL:}; model-journal=${APP_PILOT_MODEL_JOURNAL:}
app.session.secure=${SESSION_SECURE:false}
app.ai-validation.file=${APP_AI_VALIDATION_FILE:}; sha256=${APP_AI_VALIDATION_SHA256:}
logging.level.root=INFO; org.springframework.web=WARN
review.cost-enabled=${MODEL_COST_ENABLED:false}; input-price-per-million=${MODEL_INPUT_PRICE_PER_MILLION:0}
review.output-price-per-million=${MODEL_OUTPUT_PRICE_PER_MILLION:0}; daily-amount-limit=${MODEL_DAILY_AMOUNT_LIMIT:10}
review.provider=${REVIEW_PROVIDER:mock}; external-enabled=${REVIEW_EXTERNAL_ENABLED:false}; endpoint=${MODEL_ENDPOINT:}
review.api-key=${MODEL_API_KEY:${DEEPSEEK_API_KEY:}}; model=${MODEL_NAME:}; allow-local-http=${MODEL_ALLOW_LOCAL_HTTP:false}
review.connect-timeout=${MODEL_CONNECT_TIMEOUT:3s}; deadline=${MODEL_DEADLINE:60s}; max-tokens=${MODEL_MAX_TOKENS:4096}; max-response-bytes=${MODEL_MAX_RESPONSE_BYTES:131072}
review.async-enabled=${REVIEW_ASYNC_ENABLED:true}; worker-enabled=${REVIEW_WORKER_ENABLED:true}; worker-poll-interval=${REVIEW_WORKER_POLL_INTERVAL:1s}
review.worker-lease-duration=${REVIEW_WORKER_LEASE_DURATION:90s}; max-concurrent=${REVIEW_MAX_CONCURRENT:2}
review.daily-attempt-limit=${MODEL_DAILY_ATTEMPT_LIMIT:20}; daily-token-limit=${MODEL_DAILY_TOKEN_LIMIT:200000}
review.ops.worker-stale-after=${REVIEW_OPS_WORKER_STALE_AFTER:30s}; queue-warning-after=${REVIEW_OPS_QUEUE_WARNING_AFTER:60s}
review.ops.failure-window=${REVIEW_OPS_FAILURE_WINDOW:15m}; failure-threshold=${REVIEW_OPS_FAILURE_THRESHOLD:3}
```

---

## 11. 既有 Q&A / 跨合同 / 法规检索 / MCP 特性 —— 结论：**全部不存在**（需新建）

对 `src/` 全量 grep（`mcp|MCP|search_contracts|全文检索|fulltext|FULLTEXT|问答|法规|legal`）结果：

- **MCP**：src 中 0 命中。MCP 只出现在规划文档 `docs/33-总体优化与MCP接入计划.md`（M1 只读 stdio 桥 + `/api/integrations/mcp/...` 受限凭证、M2 参考资料检索、M3 写入提案、M4 远程 HTTP——均未实现）。
- **全文检索 / FULLTEXT**：0 命中（迁移 SQL 无 FULLTEXT 索引）。唯一检索是 `CatalogService` 对 title/counterparty/project 的 `LIKE`（参数化、escape，无索引利用）。
- **问答 / search_contracts / 法规 / legal**：无实现。“legal”只出现在注释性免责文案（“非法律意见”“未经法律审核”）与 `IllegalArgumentException` 等无关匹配。不存在任何法律条文快照表、问答会话表或法规抓取代码。
- **部分存在（可复用基础）**：单合同 AI 分析（八事实五检查 + 候选）、`/api/lists/*` 元数据分页（M1 `search_contracts` 的可复用底座）、版本逐段对比算法在 app.js（`compareVersions()` LCS，M1 `compare_versions` 可参考）、审批/预算/日志门禁体系（新增付费 Search/Fetch 的扩展点）。

---

## 附：对后续开发的关键提醒

1. **测试清理入口必须先修**（docs/33 P0）：禁止 13316；清理逻辑集中且按实例身份（server_uuid + datadir）校验，不能只按端口。
2. **一版本一分析假设**：`review_requests` UNIQUE(version_id,task_kind) 与 `reports.version_id` UNIQUE —— docs/33 要求“同正文换立场/规则 → 新分析记录”，需要 V20 起迁移打破该唯一性。
3. **新静态文件**必须同时加入 `LocalSecurityFilter` 的白名单（第 59 行）否则 404。
4. **新 API** 全部注册在 `ApiService.handleInternal` 的 switch/正则路由中；写操作自动获得 CSRF 校验（经 `auth.authorize(token,csrf,!GET)`），只读新接口也要自己调 `contracts.access` 做对象级鉴权。
5. 业务数据在 `zhishen_demo`（13316）；测试只准 `zhishen_test`（未来限 13317/13318）；二者目前都在 `.runtime-v6\mysql` 数据目录（非 `.runtime\mysql`）。
6. 审批文件（`APP_PILOT_REVIEW_APPROVAL_FILE`）与 AI 验证政策文件（`APP_AI_VALIDATION_FILE`）必须与 sha256 同步更新，且 `ReviewApplicationService.configurationHash`/`PilotReviewApproval.current`/`PilotModelJournal` 会在派发边界校验 —— 改提示词（`prompts/*.txt`）即改变指纹，会触发 `MODEL_CONFIGURATION_CHANGED`（需重新批准）。
