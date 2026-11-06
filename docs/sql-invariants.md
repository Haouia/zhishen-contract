# SQL 不变量与触发器核对（sql-invariants）

整理日期：2026年11月04日。逐条核对 `V1__init_schema.sql` 的 10 个触发器与需求规格说明书 §5.3 / §5.5 / §5.6 及 §7.1（SQL README）的一致性。核对结论：**全部一致，无偏差**。

## 1. 触发器逐条核对

| # | 触发器 | 目标表 / 时机 | 强制的需求条款 | 结论 |
|---|---|---|---|---|
| 1 | `trg_cvc_immutable` | `contract_version_confirmation` BEFORE UPDATE | FR-DOC-005（确认绑定版本）、SQL README §7.1「合同确认记录禁止更新」 | ✅ 一致 |
| 2 | `trg_ksn_published_immutable` | `knowledge_snapshot` BEFORE UPDATE | FR-KB-003（发布/效力正交）、§5.5「已发布…不可变快照，后续变化必须创建新快照，不得原地改写」、FR-KB-002（效力状态保留来源） | ✅ 一致 |
| 3 | `trg_ksn_published_no_delete` | `knowledge_snapshot` BEFORE DELETE | §5.5「发布失败不得删除或破坏旧版本」、SQL README §7.1「已发布知识快照禁止删除」 | ✅ 一致 |
| 4 | `trg_kbvi_require_published` | `knowledge_base_version_item` BEFORE INSERT | FR-KB-005（新索引构建验证后切换）、SQL README §7.1「知识库版本成员必须是 PUBLISHED 快照，且成员摘要与快照摘要一致」 | ✅ 一致 |
| 5 | `trg_rt_confirmations` | `review_task` BEFORE INSERT | FR-DOC-005/006（正文+主体确认）、DR-001、SQL README §7.1「审查任务必须引用 CONTENT 和 PARTY 确认，且主体名称/角色一致」 | ✅ 一致 |
| 6 | `trg_qt_question_run` | `question_task` BEFORE INSERT | §5.4（问答结果与执行状态分离）、SQL README §7.1「问答任务只能关联 QUESTION」 | ✅ 一致 |
| 7 | `trg_rres_match_run` | `review_result` BEFORE INSERT | FR-REV-006（固定规则版本）、DR-010（版本随任务固定）、SQL README §7.1「审查结果的合同版本、规则版本必须与运行记录一致」 | ✅ 一致 |
| 8 | `trg_rrev_match_result` | `review_revision` BEFORE INSERT | FR-MOD-001（候选绑定目标版本/锚点/原文/摘要）、FR-MOD-004（原文变化失效）、§5.6「锚点原文或版本摘要变化时候选失效」、DR-007 | ✅ 一致 |
| 9 | `trg_rd_match_run` | `review_decision` BEFORE INSERT | FR-MOD-005（同一事务）、§5.6、SQL README §7.1「结果版本必须是直接子版本；无内容变更时不得绑定结果版本」 | ✅ 一致 |
| 10 | `trg_qres_question_run` | `question_result` BEFORE INSERT | §5.4（`ANSWERED` 必须通过引用校验）、SQL README §7.1「问答结果只能关联 QUESTION」 | ✅ 一致 |

## 2. 由 DDL 约束/索引强制（非触发器）

| 不变量 | 实现机制 | 需求来源 |
|---|---|---|
| 同一时刻至多一个 `ACTIVE` 规则版本 / 知识库版本 | 生成列 + 唯一索引 | §5.5、SQL README §7.1 |
| 运行执行上限（模型≤8、工具≤16、结构重试≤1、搜索≤2、抓取≤3） | `CHECK` 约束 | FR-RUN-*、§5.3 |
| 外部调用 `(run_id, step_no)` 唯一 | 复合唯一键 | FR-RUN-007、DR-011 |
| 幂等键 `(scope, idempotency_key)` 唯一 | 复合唯一键 | IR-008、FR-MOD-006 |
| 费用未知时金额须为 NULL | `CHECK` 约束 | FR-EXT-007、§5.3 |
| 审查结果每项规则至多一条、总计≤5 | 唯一约束 / CHECK | FR-REV-001 |
| 外键全部 `RESTRICT`（无级联删除） | 外键定义 | DR-012（删除策略未定） |

## 3. 应用层负责、数据库仅兜底

以下不变量由业务事务 / 提交前校验保证，数据库只能部分兜底，`91_verify_data.sql` 复核：

- 审查结果**恰好** 5 项（DB 仅保证 ≤5 + 每规则唯一）；`RISK/NO_ISSUE` 有合同证据、`MISSING` 无证据。
- `ANSWERED` 必须有 ≥1 条引用且 `PASSED`。
- 活动任务数 ≤2、排队位置、状态迁移合法性（§5.3）。
- 同一幂等键异摘要须冲突、不得复用（IR-008）。
- 合同当前版本指针、知识库版本计数、引用片段可定位性（`91_verify_data.sql` 复核）。

## 4. 与旧项目 `schema.validate_review` 的对应

| 旧项目校验（Python） | 数据库强制 | 关系 |
|---|---|---|
| 五项各一次 | 每规则唯一 + ≤5 + `91` 复核恰好 5 | Python 快校验，DB 兜底 + 巡检 |
| 全文覆盖前置（MISSING/NO_ISSUE） | 无直接约束 | 应用层（`run_block_coverage`）+ 巡检 |
| 引用子串证据 | `citation_quote_digest_mismatch` 巡检 | 应用层 + 巡检 |
| 修改绑定原文/摘要 | `trg_rrev_match_result` | 触发器硬强制 |
| 待确认占位（新增数字） | 无 | 应用层（FR-MOD-002） |

## 5. 结论

10 个触发器与需求 §5.3 / §5.5 / §5.6 逐条一致，无偏差；生成列、CHECK、唯一键与外键 RESTRICT 覆盖了其余数据库强制项；状态迁移合法性、恰好 5 项、引用可定位性等由应用层事务 + `91_verify_data.sql` 巡检兜底。本文件作为阶段② JdbcClient 手写 SQL 的对照基准。
