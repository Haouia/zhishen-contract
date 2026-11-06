# 智审合同 MySQL 数据库设计

本文档说明 `SQL/` 目录下的数据库脚本、表结构、状态模型、版本固定规则、种子数据边界和执行方式。

- 目标数据库：MySQL 8.0.26 及以上，InnoDB，`utf8mb4` / `utf8mb4_0900_ai_ci`
- 脚本组织：Flyway 版本化迁移（`V1__`、`V2__`、`V3__`），只向前迁移
- 业务定位：MySQL 保存合同、任务、结果、引用、确认、知识发布、外部调用和审计等**权威业务数据**
- 不在 MySQL 中保存向量：向量索引由 Chroma 构建，可从 `knowledge_snapshot` / `knowledge_chunk` 重建
- 不保存 LangGraph 检查点：检查点由 SQLite 保存；Redis 仅作缓存，均不作为业务事实来源
- Python Agent 不直接写业务表：业务写入由 Java/Spring Boot 服务层统一完成

> 本次交付是数据库设计与脚本，不包含真实模型、法律 MCP 或官方网页的接入实现。

---

## 1. 目录与执行顺序

```text
SQL/
├── 00_create_database.sql          创建数据库（执行一次）
├── migrations/
│   ├── V1__init_schema.sql         40 张表、10 个触发器、约束与索引
│   ├── V2__reference_data.sql      规则、模型、空知识库、官方来源、预算账户
│   └── V3__reporting_views.sql     7 个只读报表视图
├── tools/
│   ├── 90_drop_all_dev.sql         仅限本机开发的重置脚本（危险）
│   └── 91_verify_data.sql          数据一致性检查（只读，全部应为 0）
└── README.md
```

手工执行顺序：

```bash
# 1. 创建数据库
mysql -h 127.0.0.1 -P 3306 -u root -p \
  --default-character-set=utf8mb4 < 00_create_database.sql

# 2. 按版本顺序执行迁移
mysql -h 127.0.0.1 -P 3306 -u root -p \
  --default-character-set=utf8mb4 contract_review \
  < migrations/V1__init_schema.sql

mysql -h 127.0.0.1 -P 3306 -u root -p \
  --default-character-set=utf8mb4 contract_review \
  < migrations/V2__reference_data.sql

mysql -h 127.0.0.1 -P 3306 -u root -p \
  --default-character-set=utf8mb4 contract_review \
  < migrations/V3__reporting_views.sql

# 3. 一致性检查，最后应输出 overall = PASS、total_violations = 0
mysql -h 127.0.0.1 -P 3306 -u root -p \
  --default-character-set=utf8mb4 contract_review \
  < tools/91_verify_data.sql
```

如果使用 Flyway：

- 把 `migrations/` 配为迁移目录，例如开发环境 `spring.flyway.locations=filesystem:../SQL/migrations`；
- `00_create_database.sql` 不属于版本迁移，仍由 DBA 或初始化脚本单独执行；
- 已执行的迁移文件不得修改，否则 Flyway 校验和会失败；变更请新增 `V4__...sql`；
- 生产环境先备份，再执行迁移。

重置本机开发库：

```bash
# 会删除整个 contract_review 数据库，禁止在生产或演示环境执行
mysql -h 127.0.0.1 -P 3306 -u root -p < tools/90_drop_all_dev.sql
```

---

## 2. 连接配置与运行环境

建议通过环境变量注入连接信息，不把密码写入仓库：

```bash
export DB_HOST=127.0.0.1
export DB_PORT=3306
export DB_NAME=contract_review
export DB_USER=contract_app
export DB_PASSWORD='由部署环境注入的强密码'
```

JDBC 连接示例（本地开发）：

```text
jdbc:mysql://127.0.0.1:3306/contract_review
  ?useUnicode=true
  &characterEncoding=utf8
  &connectionTimeZone=UTC
  &forceConnectionTimeZoneToSession=true
  &allowPublicKeyRetrieval=true
  &useSSL=false
```

- `connectionTimeZone=UTC` 与库内 `DATETIME(3)` 统一使用 UTC；展示层再按用户时区转换。
- `useSSL=false` 只允许本机开发。生产环境必须启用 TLS，并关闭 `allowPublicKeyRetrieval`。
- 应用账号只授予必要的 DML 权限；Flyway/迁移账号单独授予 DDL 权限。
- `00_create_database.sql` 中的建号语句默认注释，启用前必须替换强密码。
- 首版本机单用户部署默认只监听 `127.0.0.1`，不得直接暴露公网。

---

## 3. 建模约定

| 项目 | 约定 |
|---|---|
| 业务主键 | `CHAR(36) CHARACTER SET ascii COLLATE ascii_bin` 保存 UUID |
| 高写入子表 | `citation`、`review_finding`、`external_call`、`budget_ledger`、`run_event` 等使用 `BIGINT UNSIGNED AUTO_INCREMENT`，减少二级索引体积 |
| 摘要 | `CHAR(64) CHARACTER SET ascii COLLATE ascii_bin` 保存 SHA-256；使用 `SHA2(..., 256)` 计算 |
| 时间 | `DATETIME(3)`，统一存 UTC，不使用会随会话时区转换的 `TIMESTAMP` |
| 金额 | `BIGINT` 微单位（1 CNY = 1,000,000 微单位）；费用未知时 `cost_known=0` 且金额为 `NULL`，禁止写 0 |
| 枚举 | 使用数据库 `ENUM` 保存稳定的英文状态值；中文展示由应用层映射 |
| 文本 | 合同正文用 `MEDIUMTEXT`；知识全文、回答等用 `LONGTEXT`；原文件用 `LONGBLOB` |
| 字符计数 | `contract_block.char_count` 使用 `CHAR_LENGTH(text)`，一个汉字计 1，并由 `CHECK` 强制 |
| JSON | 仅用于定位信息、报告快照、检索范围等可变载荷；状态、版本、金额等关键字段不放进 JSON |
| 外键 | 全部 `ON DELETE RESTRICT ON UPDATE RESTRICT`，不使用级联删除 |
| 删除策略 | 数据保留与删除策略尚未最终确定（需求 DR-012）；当前不做物理删除，不做软删除字段 |
| 全文检索 | MySQL 不建全文索引；检索由 Chroma 完成，MySQL 保存可重建索引的原文与分块 |
| 初始化数据 | 只写参考数据和空知识库，不写虚构法规、真实合同或敏感资料 |

`contract_version`、`knowledge_snapshot` 等版本型数据按“追加写”使用；`knowledge_snapshot` 发布后由触发器禁止原地修改和删除，`contract_version_confirmation` 由触发器禁止更新。应用层不得改写已确认的合同版本正文。

---

## 4. 实体关系总览

```text
contract 1 ─── n contract_version 1 ─── 1 contract_version_source
                              │ 1 ─── n contract_block
                              │ 1 ─── n contract_version_confirmation
                              │ 1 ─── n agent_run
                              │ 1 ─── n review_revision（作为目标版本）

agent_run 1 ─── 0..1 review_task
          1 ─── 0..1 question_task 1 ─── n question_task_contract
          1 ─── n run_status_history / run_event / external_call / supplement_attempt
          1 ─── 0..1 review_result 1 ─── 5 review_finding
          1 ─── 0..1 question_result 1 ─── n question_citation
          1 ─── n budget_ledger

review_result 1 ─── n review_finding n ─── n citation（review_finding_citation）
review_result 1 ─── n review_revision
review_decision 1 ─── n revision_decision_item
review_decision 1 ─── 0..1 新 contract_version（必须是运行版本直接子版本）

knowledge_source 1 ─── n knowledge_snapshot 1 ─── n knowledge_chunk
knowledge_base_version n ─── n knowledge_snapshot（knowledge_base_version_item）
knowledge_snapshot 1 ─── n official_source_check / knowledge_snapshot_review
legal_reference ─── 0..1 knowledge_snapshot（promoted_snapshot_id）

external_call 1 ─── n manual_call_review
external_call 1 ─── n legal_reference
idempotency_record 按 (scope, idempotency_key) 唯一
```

说明：

- `agent_run` 是审查任务和问答任务的公共头，`run_type` 区分 `REVIEW` / `QUESTION`；任务状态统一保存在 `agent_run.status`。
- `review_task` 和 `question_task` 是类型扩展表，通过主键与外键保证一条运行记录只能有一种任务类型。
- `contract.current_version_id`、`contract_version.created_by_run_id`、`contract_version.created_by_decision_id` 构成循环引用，V1 在表创建完成后通过 `ALTER TABLE` 补充外键。
- `knowledge_base_version` 只引用已发布快照；`knowledge_base_version_item` 同时冻结快照内容摘要，防止发布后替换内容。
- 向量和模型调用结果不进入 MySQL 的业务主键链路；Chroma 是派生索引，可重建。

---

## 5. 表目录

### 5.1 配置、规则与费用（5 张）

| 表 | 用途 |
|---|---|
| `model_profile` | 模型配置；真实模型默认禁用，单价未知保持 `NULL`，不写 0 |
| `review_rule_version` | 审查规则版本；`status='ACTIVE'` 的版本通过生成列唯一索引保证最多一个 |
| `review_rule` | 五项规则：`PAYMENT`、`DELIVERY`、`ACCEPTANCE`、`IP`、`LIABILITY`；每个版本最多各一条 |
| `budget_account` | 单例预算账户（`id=1`），币种、预算上限、已预留、已花费；上限未知为 `NULL` |
| `budget_ledger` | 预算预留、释放、结算、调整流水；预留为正，释放为负，未知费用不得记为 0 |

### 5.2 知识资料、法条与知识库（9 张）

| 表 | 用途 |
|---|---|
| `official_source_registry` | 官方来源域名登记；默认禁用，未配置允许路径前不得抓取 |
| `knowledge_source` | 法规/资料主数据：来源类型、发布机关、是否官方登记、启用状态 |
| `knowledge_snapshot` | 资料某个修订版本的全文快照；发布状态与法律效力状态相互独立；发布后不可原地修改 |
| `official_source_check` | 官方来源核对记录：`NO_CHANGE` / `CHANGED` / `FAILED`；发现变化必须关联新快照 |
| `knowledge_snapshot_review` | 资料发布审核记录；冻结审核时的内容摘要和状态迁移 |
| `knowledge_chunk` | 检索分块、定位元数据和内容摘要；不保存向量 |
| `knowledge_base_version` | 知识库版本：构建、校验、激活、退役；最多一个 `ACTIVE`，记录 Chroma 集合名和统计数 |
| `knowledge_base_version_item` | 知识库版本与已发布快照的成员关系；写入时校验发布状态和内容摘要 |
| `legal_reference` | 法律 MCP、官方网页、本地知识库或模拟来源的法条引用；效力状态未知必须有来源说明 |

### 5.3 合同与导出（6 张）

| 表 | 用途 |
|---|---|
| `contract` | 合同主数据；保存当前版本指针和 `ACTIVE` / `ARCHIVED` 状态 |
| `contract_version` | 合同版本正文、正文摘要、父版本、创建运行/决定；版本号在合同内唯一 |
| `contract_version_source` | 原始输入快照：文件原文件，或粘贴文本的逐字快照；摘要语义独立于正文摘要 |
| `contract_block` | 块级正文和定位信息（PDF 页、DOCX 段落/表格、粘贴段落）；块号、顺序号唯一 |
| `contract_version_confirmation` | 正文确认和主体确认；追加写，触发器禁止更新 |
| `contract_export` | 导出文件元数据；分别保存期望正文摘要与实际回读摘要，校验通过才可标记 `PASSED` |

### 5.4 运行、任务与外部调用（8 张）

| 表 | 用途 |
|---|---|
| `agent_run` | 审查/问答运行公共头；固定合同版本、知识库版本、规则版本、模型标识和查询日期；执行上限与费用字段 |
| `run_status_history` | 运行状态迁移历史，供重启恢复和审计 |
| `review_task` | 审查任务扩展：我方主体、主体确认记录、正文确认记录 |
| `question_task` | 问答任务扩展：问题文本、范围模式、补充信息后的原问题关联 |
| `question_task_contract` | 问答选定的合同版本；顺序 1—10，默认最多 10 份 |
| `supplement_attempt` | 本地→法律 MCP→官方网页的补查尝试；记录真实状态、检索/抓取次数和错误 |
| `external_call` | 模型/MCP/网页调用；`(run_id, step_no)` 唯一，记录请求指纹、发送状态、响应摘要、复用关系和费用 |
| `manual_call_review` | 发送结果不明调用的人工核对：操作人、供应商依据、原请求指纹、结论、预算释放标记 |

### 5.5 结果、引用与决策（11 张）

| 表 | 用途 |
|---|---|
| `run_event` | 运行事件：模型调用、工具调用、校验、补查、人工决定、导出、恢复等 |
| `citation` | 统一引用：来源类型、来源 ID、版本、位置、原文片段、片段摘要和校验状态 |
| `review_result` | 审查结果头：每运行一条，记录五项结果、校验状态、全文覆盖计数和报告快照 |
| `review_finding` | 五项审查发现；每项规则最多一条，序号 1—5，状态为四类业务状态 |
| `review_finding_citation` | 审查发现与引用的多对多关系；区分合同证据 `EVIDENCE` 与参考资料 `REFERENCE` |
| `review_revision` | 修改候选：目标版本、锚点块、原文、替换文本、原因和原文摘要；原文变化即失效 |
| `question_result` | 问答业务结果：回答、资料不足、需补充信息、失败，以及补查和校验状态 |
| `question_citation` | 问答结果与引用的多对多关系，按序号排序 |
| `run_block_coverage` | 审查运行实际读取过的合同块及读取次数，用于全文覆盖验收 |
| `review_decision` | 人工修改决定：接受/拒绝数量、结果版本、无内容变更标记 |
| `revision_decision_item` | 每条修改候选的接受/拒绝明细 |

### 5.6 幂等与审计（1 张）

| 表 | 用途 |
|---|---|
| `idempotency_record` | 通用幂等记录；`(scope, idempotency_key)` 唯一，保存请求摘要、状态和资源指针 |

---

## 6. 核心状态模型

### 6.1 任务/运行状态（`agent_run.status`）

| 状态 | 含义 |
|---|---|
| `QUEUED` | 已创建，等待执行槽；活动任务达到两个时排队 |
| `RUNNING` | 获得执行槽并正在处理 |
| `AWAITING_APPROVAL` | 等待人工确认（仅审查任务；数据库禁止问答任务进入该状态） |
| `COMPLETED` | 已产出通过校验的业务结果 |
| `FAILED` | 失败；必须保存错误原因，不得保存为成功结果 |
| `PENDING` | 待处理：外部付费请求发送结果不明或需要人工核对；不得自动重发或切换供应商 |

### 6.2 审查发现（`review_finding.status`）

| 状态 | 含义 |
|---|---|
| `RISK` | 发现明确风险 |
| `MISSING` | 应有关键条款但缺失 |
| `NO_ISSUE` | 已检查且未发现问题 |
| `UNCERTAIN` | 原文不足或含义不清，无法确定 |

### 6.3 问答业务结果（`question_result.business_status`）

| 状态 | 含义 |
|---|---|
| `ANSWERED` | 已给出回答，必须至少有一条引用，并通过结果校验 |
| `INSUFFICIENT` | 资料不足，必须记录原因 |
| `NEEDS_INFO` | 需要用户补充信息，必须记录所需信息 |
| `FAILED` | 失败，必须记录失败原因，不得计为成功回答 |

### 6.4 知识快照发布与法律效力（两个正交维度）

发布状态 `publish_status`：

```text
PENDING_VERIFICATION → PENDING_REVIEW → PUBLISHED
                                   └──→ REJECTED
```

法律效力状态 `legal_effect_status`：

```text
IN_FORCE / REPEALED / UNKNOWN
```

- 发布状态表示“资料是否已通过发布审核”，法律效力表示“该法规当前是否有效”，两者不得合并成一个字段。
- `IN_FORCE` / `REPEALED` 必须提供 `legal_effect_source`；无法确认时写 `UNKNOWN`。
- 快照一旦 `PUBLISHED`，触发器禁止原地修改和删除；修正必须创建新修订版本并重新审核。
- 发布状态为 `REJECTED` 时，其审核记录必须说明原因。

### 6.5 知识库版本（`knowledge_base_version.status`）

```text
DRAFT → BUILDING → VALIDATED → ACTIVE → RETIRED
   └──────────────┴──────────→ FAILED
```

- 生成列唯一索引保证全库最多一个 `ACTIVE` 知识库版本。
- `ACTIVE` 必须已通过校验、已记录索引构建时间和激活时间；构建失败不得标记为通过。
- `snapshot_count` / `chunk_count` 必须与实际成员和分块数一致，由应用在同一事务内维护，并由 `91_verify_data.sql` 复核。

### 6.6 外部调用发送状态（`external_call.send_state`）

| 状态 | 含义 |
|---|---|
| `RESERVED` | 已预留步骤和预算，尚未发送 |
| `SENDING` | 已发出，等待结果 |
| `UNCERTAIN` | 发送结果不明，必须转人工核对；禁止自动重发或换供应商 |
| `DONE` | 已成功完成，必须有响应摘要 |
| `FAILED` | 确认失败，记录错误 |

`sending` 或 `uncertain` 不是成功；`manual_call_review.conclusion` 只能是 `CONFIRMED_DONE`、`CONFIRMED_NOT_SENT`、`INCONCLUSIVE`。未明确时保持待处理。

### 6.7 修改决定与修改候选

- 修改候选状态：`PROPOSED` / `INVALIDATED`；失效必须记录时间和原因。
- 修改操作：`REPLACE` / `INSERT_BEFORE` / `INSERT_AFTER`。
- `review_decision.no_content_change=1` 时，接受数为 0 且结果版本必须为空；接受数大于 0 时必须产生直接子版本。
- `revision_decision_item` 的接受/拒绝数量必须与 `review_decision.accepted_count` / `rejected_count` 一致。

---

## 7. 版本固定、幂等与关键不变量

### 7.1 数据库强制

以下规则由约束或触发器强制，绕过应用直接写库也会被拒绝：

- 同一时刻最多一个 `ACTIVE` 规则版本和知识库版本（生成列 + 唯一索引）。
- 审查运行必须固定合同版本和规则版本；问答运行不能进入 `AWAITING_APPROVAL`。
- 运行执行上限：模型轮次 ≤ 8、工具调用 ≤ 16、结构重试 ≤ 1、搜索合计 ≤ 2、抓取合计 ≤ 3。
- 审查任务必须引用任务所固定合同版本的 `CONTENT` 和 `PARTY` 确认，且主体名称/角色一致。
- 审查结果中的合同版本、规则版本必须与运行记录一致。
- 修改候选的锚点块必须存在，原文必须等于锚点块文本，原文摘要必须等于目标版本正文摘要。
- 修改决定的结果版本必须是运行合同版本的直接子版本；无内容变更时不得绑定结果版本。
- 问答任务和问答结果只能关联 `QUESTION` 类型的运行记录。
- 知识库版本成员必须是 `PUBLISHED` 快照，且成员摘要与快照摘要一致。
- 已发布知识快照禁止原地更新和删除；合同确认记录禁止更新。
- 外部调用 `(run_id, step_no)` 唯一；`DONE` 必须有响应摘要；步骤号 ≥ 1。
- 费用未知时不得填写金额；费用已知时必须同时有金额和币种。
- 幂等键 `(scope, idempotency_key)` 唯一。
- 外键全部 `RESTRICT`，不会因删除父行而级联清除审计数据。

### 7.2 应用层与 `91_verify_data.sql` 复核

以下规则依赖业务事务或提交前校验，数据库只能做部分兜底，不能完全代替应用：

- 审查结果必须恰好有 5 项发现；数据库只保证最多 5 项、每项规则唯一。
- `RISK` / `NO_ISSUE` 必须有合同证据；`MISSING` 不应绑定合同证据。
- `ANSWERED` 必须有引用且校验状态为 `PASSED`。
- 任意一次运行的活动任务数最多两个；排队位置、状态迁移合法性由服务层维护。
- 同一幂等键但请求摘要不同，必须返回冲突，不得复用旧资源。
- 同一外部调用步骤但请求指纹不同，必须拒绝复用并保留冲突证据。
- 合同版本、知识库版本、规则版本和模型标识在任务创建后不得替换。
- 知识库版本计数、合同当前版本指针、引用片段可定位性等由 `91_verify_data.sql` 定期复核。
- 合同确认记录禁止更新；已发布知识快照禁止原地修改和删除。合同版本正文按“只追加”使用，服务层不得改写；`91_verify_data.sql` 会复核正文摘要与引用片段。

---

## 8. 主要业务流程

### 8.1 合同导入与审查

1. 创建 `contract`，导入或粘贴正文，生成 `contract_version` 和 `contract_version_source`。
2. 按 PDF/DOCX/文本定位切分 `contract_block`，写入块号和位置。
3. 用户显式确认正文与主体，写入 `contract_version_confirmation`；未确认不得创建审查任务。
4. 创建 `agent_run`（`run_type='REVIEW'`），固定合同版本、知识库版本、规则版本、模型标识和查询日期；创建 `review_task`。
5. Agent 按块读取合同并写 `run_block_coverage`；提交 `review_result`、5 条 `review_finding`、`citation` 和 `review_revision`。
6. 校验通过后运行进入 `COMPLETED`；人工在 `review_decision` 中逐条接受/拒绝修改。
7. 接受修改后生成直接子版本 `contract_version`，按同一套块规则重建 `contract_block`，并更新 `contract.current_version_id`。
8. 导出时写 `contract_export`，回读正文摘要与期望摘要一致才标记 `PASSED`。

### 8.2 合同问答

1. 创建 `agent_run`（`run_type='QUESTION'`），固定知识库版本、模型标识和查询日期。
2. 写 `question_task`，用 `question_task_contract` 固定检索范围；默认最多 10 份合同。
3. 本地资料不足时，按“本地 → 法律 MCP → 官方网页”顺序补查；每次尝试写 `supplement_attempt`，每次外部调用写 `external_call`。
4. 结果写 `question_result` 和 `question_citation`；`ANSWERED` 必须有引用并通过校验，资料不足或需补充信息必须如实记录。
5. 外部调用发送结果不明时进入 `UNCERTAIN`，任务进入 `PENDING`；人工核对写 `manual_call_review`，不得自动重发。

### 8.3 知识资料发布与知识库构建

1. 登记 `knowledge_source` 和 `official_source_registry`；官方来源默认禁用。
2. 获取资料后写 `knowledge_snapshot`，保存全文摘要、获取方式、发布状态和效力状态。
3. 官方来源核对写 `official_source_check`；发现变化必须关联新快照。
4. 发布审核写 `knowledge_snapshot_review`，审核通过后改为 `PUBLISHED`；发布后内容不可变。
5. 将已发布快照加入 `knowledge_base_version_item`，构建 Chroma 索引并写 `knowledge_chunk`。
6. 构建、校验完成后更新 `knowledge_base_version` 的统计、索引时间和校验状态，再激活为 `ACTIVE`。

---

## 9. 报表视图

| 视图 | 用途 |
|---|---|
| `v_active_knowledge_base` | 当前活动知识库版本及其统计、索引信息 |
| `v_run_overview` | 运行概览：类型、状态、合同、版本、模型、耗时、费用 |
| `v_review_awaiting_decision` | 运行状态为 `AWAITING_APPROVAL`、等待人工决定的审查任务 |
| `v_external_calls_needing_attention` | `SENDING` / `UNCERTAIN` 等需要核对的外部调用 |
| `v_published_knowledge` | 已发布知识快照及其法律效力状态 |
| `v_contract_version_summary` | 合同版本、块数、父版本、创建来源摘要 |
| `v_review_finding_audit` | 审查发现与引用、修改候选的审计视图 |

视图是只读查询封装，不承担权限控制；接口层仍需按用户和任务范围过滤。

---

## 10. 种子数据与真实性边界

`V2__reference_data.sql` 只写入以下参考数据：

| 数据 | 内容 | 说明 |
|---|---|---|
| 规则版本 | `service-provider-v1`，5 条规则 | 内容与 `contract_agent/rules.json` 对齐；是商业风险清单，不是法律意见 |
| 模型配置 | 离线替身 1 条；通义千问、DeepSeek 占位各 1 条 | 离线替身仅用于测试/指定样本演示；真实模型默认禁用，单价为 `NULL` |
| 知识库版本 | `kb-bootstrap-empty-v1` | **空知识库引导版本**，0 快照、0 分块，`embedding_model_version=bootstrap-empty-not-indexed`；不代表真实索引已完成 |
| 官方来源 | 国家法律法规数据库、中国政府网、最高人民法院 | 仅登记，全部禁用，未配置允许路径，不抓取 |
| 预算账户 | 单例 CNY 账户 | 预算上限未知，保持 `NULL` |

必须遵守：

- 不写入虚构法规、虚假案例、伪造评测资料或真实合同；
- 真实模型、法律 MCP、官方网页默认关闭，启用前必须配置凭证、预算、允许清单并完成冒烟验证；
- 空知识库处于 `ACTIVE` 只表示“可被任务选中”，界面必须明确标注“空知识库/引导版本”；
- 离线替身的输出不得对任意合同伪装成真实模型审查结论；
- 未知费用不得记录为 0；未知法律效力必须保持 `UNKNOWN` 并说明来源。

---

## 11. 安全、隐私与运维

- **凭证**：数据库密码、模型密钥、MCP 凭证只从环境变量或密钥管理系统读取，不提交仓库。
- **最小权限**：应用账号只授予所需 DML；迁移账号单独管理；生产禁用 `DROP`。
- **敏感数据**：`contract_version_source.original_content`、`contract_version.extracted_text`、`knowledge_snapshot.content` 可能包含商业秘密，需磁盘/备份加密和访问审计。
- **外部调用**：`external_call.request_summary` 只存脱敏摘要，禁止存完整合同正文、密钥或个人敏感信息；`response_payload` 同样最小化。
- **事件日志**：`run_event.details_json` 不得写完整合同文本、凭证或可识别个人信息。
- **传输**：生产启用 TLS；本地开发才允许 `useSSL=false`。
- **备份**：

  ```bash
  mysqldump -h 127.0.0.1 -P 3306 -u root -p \
    --single-transaction --routines --triggers \
    --default-character-set=utf8mb4 contract_review > contract_review_backup.sql
  ```

- **恢复演练**：备份必须实际恢复验证；触发器、视图和外键需在恢复后重新检查。
- **保留与删除**：需求 DR-012 尚未确定最终保留期限和删除方式；当前脚本不提供级联删除，也不实现自动清理。
- **一致性巡检**：迁移后、演示前和批量导入后执行 `tools/91_verify_data.sql`，任何非 0 计数都必须先定位原因。

---

## 12. 验证记录

在 MySQL 8.0.26（InnoDB，`utf8mb4_0900_ai_ci`）临时实例上完成以下验证：

| 项目 | 结果 |
|---|---|
| 从空库执行 `00` + `V1` + `V2` + `V3` | 成功，无错误 |
| 基础对象 | 40 张表、7 个视图、10 个触发器 |
| 种子数据一致性检查 | `overall = PASS`，`total_violations = 0` |
| 完整业务链路（合同版本、确认、审查、5 项发现、引用、修改、决定、新版本、导出、问答） | 成功，`happy_path_ok`，一致性检查 `PASS` |
| 负向约束测试 | 29 项全部按预期报错，`passed=29, failed=0` |
| 发布快照不可变、知识库成员摘要、任务类型、版本子关系等触发器 | 均按预期拒绝非法写入 |

本次验证不包含真实模型、法律 MCP 或官方网页调用，也不代表真实知识库索引和真实法律资料审核已完成。

---

## 13. 变更记录

| 版本 | 内容 |
|---|---|
| V1 | 40 张业务表、外键、检查约束、10 个触发器 |
| V2 | 规则、模型占位、空知识库、官方来源、预算账户种子数据 |
| V3 | 7 个只读报表视图 |
| tools/91 | 跨表一致性检查脚本，全部计数应为 0 |
