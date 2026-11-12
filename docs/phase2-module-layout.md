# 阶段② Java 模块划分（phase2-module-layout）

整理日期：2026年11月04日。记录 T2.2「Java 模块划分（单 Maven 模块，本机单用户部署）」的产出：完整包结构、聚合划分与依赖方向。全部骨架类编译通过、Spring 上下文可加载（health UP）。

## 1. 包结构（com.contractreview）

```
com.contractreview
├── common          ApiError / ErrorCode / IdempotencyService          ← 基础层（已实现）
├── api
│   ├── rest
│   │   ├── contracts   ContractController    POST /import、GET versions、confirmations
│   │   ├── reviews     ReviewController      POST 审查运行、GET result、decision
│   │   ├── questions   QuestionController    POST 问答运行、GET result
│   │   ├── knowledge   KnowledgeController   知识库/快照/官方来源
│   │   └── runs        RunController         GET 运行/events/calls、POST recover
│   └── internal        GatewayController     Python → Java 反向网关（model/tools/mcp/context）
├── agent           RunCoordinator / ExecutionSlotManager / AgentStateMachine /
│                   RunDispatcher / RecoveryService / ToolAllowlist
├── gateway         ModelGatewayService / ToolGatewayService / ExternalCallService / RequestFingerprint
├── budget          BudgetService（budget_account FOR UPDATE + budget_ledger）
├── model           ChatModelAdapter / OfflineDummyResponder / SampleBindingService
├── mcp             McpClientService（阶段⑤实现，本阶段禁用态）
├── python          PythonClient（RestClient，无重试、超时 60s、INTERNAL_TOKEN）
├── service         ImportService / ContractService / ReviewService / QuestionService /
│                   KnowledgeService / ApprovalService / ExportService / RunQueryService
└── persistence     8 个聚合 Repository（JdbcClient 手写 SQL，不用 JPA）
```

## 2. 依赖方向

```text
api.rest.* ──→ service ──→ persistence ──→ MySQL（JdbcClient）
api.rest.runs ──→ agent.RecoveryService
service ──→ python.PythonClient ──→ Python FastAPI(8100)
Python ──→ api.internal.GatewayController ──→ gateway ──→ persistence / model / budget
```

- **Controller → Service → Repository**：单向，业务写库只在 service 层，Python 不直接写业务表。
- **Python 反向网关**：Python 需要模型/工具/MCP/上下文时，调 Java 的 `/internal/gateway/*`（模型单次调用、预算、去重、样本绑定都在 Java 侧，服务端绑定才可信）。
- **common 不依赖 persistence**：IdempotencyService 直接 JdbcClient 操作单表 idempotency_record。

## 3. 聚合划分（persistence → 40 表）

| Repository | 负责表 | 数量 |
|---|---|---|
| ContractRepository | contract, contract_version, contract_version_source, contract_block, contract_version_confirmation, contract_export | 6 |
| RunRepository | agent_run, run_status_history, run_event, review_task, question_task, question_task_contract, supplement_attempt | 7 |
| ResultRepository | review_result, review_finding, citation, review_finding_citation, review_revision, run_block_coverage, question_result, question_citation | 8 |
| DecisionRepository | review_decision, revision_decision_item | 2 |
| ExternalCallRepository | external_call, manual_call_review | 2 |
| KnowledgeRepository | knowledge_source, knowledge_snapshot, knowledge_chunk, knowledge_base_version, knowledge_base_version_item, official_source_registry, official_source_check, knowledge_snapshot_review, legal_reference | 9 |
| ConfigRepository | model_profile, review_rule_version, review_rule, budget_account | 4 |
| BudgetRepository | budget_ledger | 1 |
| （common.IdempotencyService） | idempotency_record | 1 |

合计 40 表，与 SQL README §5 表目录一一对应。

## 4. 关键决策

1. **JdbcClient 手写 SQL，不用 JPA**：40 表含生成列/ENUM/触发器强不变量，显式 SQL 便于对照 DDL 与 EXPLAIN 优化。
2. **common 层已完整实现**：ErrorCode（稳定错误码枚举）、ApiError（record，不泄露密钥/堆栈）；IdempotencyService 签名已定、实现留 T2.5。
3. **RequestFingerprint 已实现 SHA-256**：同键同指纹复用、同键异指纹 409（EXR-004）的底层工具已就绪。
4. **各业务骨架方法体留 TODO(T2.x)**：模块边界与职责先定型，具体实现按 T2.3~T2.8 逐段填充。

## 5. 验证

```bash
cd backend && mvn -q -DskipTests compile   # 退出码 0（39 个骨架类）
mvn spring-boot:run                        # 启动成功，health UP（本机需先 export SPRING_PROFILES_ACTIVE=dev；优化期已将默认 profile 改为 prod）
```

冒烟启动 `Started ContractReviewApplication`，`/actuator/health` 返回 `{"status":"UP"}`，39 个骨架 bean 全部成功加载（含 PythonClient 的 RestClient 手动构建）。

## 6. Python 服务（T2.3 FastAPI 骨架）

新建 `python-service/`（uv 项目，Python 3.12），包 `contract_service`：

```
python-service/
├── pyproject.toml           fastapi + uvicorn + langgraph + pydantic + httpx + python-docx + pypdf
├── contract_service/
│   ├── schema.py            复制（validate_review 完整，供 Java→Python validate-review）
│   ├── documents.py         原样复用（parse_document + export_docx）
│   ├── rules.json           复制（service-provider-v1 五项规则）
│   ├── gateway_client.py    新建（httpx 调 Java 网关：无重试、超时 60s、INTERNAL_TOKEN）
│   ├── tools.py             改造（仅保留工具定义 TOOL_SPECS/DESCRIPTIONS，执行移交 Java）
│   ├── agent.py             改造（LangGraph 四节点，model/tools 经 gateway_client，删 store/model 依赖）
│   └── api/main.py          新建（FastAPI 路由 parse/export-docx/validate-review/agent/health）
```

- **原样复用**：schema.py（validate_review）、documents.py（parse/export）、rules.json，相对导入在新包名下依然有效。
- **删除依赖**：store.py（SQLite 工作区）、model.py（DeepSeek 直连）—— 业务事实在 Java MySQL，模型/工具调用经 Java 网关。
- **gateway_client.py 完整实现**：`GatewayClient` 提供 `run_context` / `model_call` / `tool_execute` / `health`，错误统一抛 `GatewayError(code, message)`。

### T2.3 验证（实测）

- `uv sync` 依赖安装成功；`uv run python -c "import contract_service.api.main"` 路由注册成功。
- `uv run uvicorn ... --port 8100` 启动，`GET /internal/health` → `{"status":"UP","service":"contract-service"}`。
- 端到端：`POST /internal/parse`（dev-01.docx）→ 9 块、sha256=`8e425ad8...af288ad`（与阶段① bindings.json 一致）；`POST /internal/validate-review`（dev-01-report + 全块 seen）→ 200，5 findings + 1 revision 通过校验。

## 7. T2.5 状态机与执行槽（已实现）

实现于 `com.contractreview.agent` 与 `common`，覆盖计划文档 T2.5 四项：

- **`AgentStateMachine`**：`RunStatus` 六态枚举 + `canTransition` 合法迁移判定（QUEUED→RUNNING→{AWAITING_APPROVAL,COMPLETED,FAILED,PENDING}、AWAITING_APPROVAL→{COMPLETED,FAILED}、PENDING→{RUNNING,COMPLETED,FAILED}）；`transition` 用乐观锁 `UPDATE ... WHERE status=from` + 同事务写 `run_status_history`。
- **`ExecutionSlotManager`**：公平 `Semaphore(2)`，槽只绑定 RUNNING（`tryAcquire`/`release`），`availableSlots` 供提升判定。
- **`RunCoordinator.createRun`**：`@Transactional` 同事务写 `idempotency_record` + `agent_run(QUEUED)` + 类型扩展表；scope 以 SQL 为准用 `CREATE_REVIEW`/`CREATE_QUESTION`（计划文档所记 `RUN_CREATE` 非权威，`idempotency_record.scope` ENUM 无此值）。
- **计数上限**：`RunRepository.tryIncrementCounter` 用 `UPDATE ... WHERE col < max` 受影响行数强制，DB `chk_ar_limits` CHECK 兜底；`Counter` 枚举白名单列名（MODEL_ROUNDS=8/TOOL_CALLS=16/STRUCTURE_RETRIES=1）。

新增 `common.ConflictException`（携带 `ErrorCode`，供幂等异摘要/乐观冲突，后续 API 层全局处理转 409）。`RunDispatcher.dispatch` 已实现取槽→转 RUNNING→归还槽骨架，实际 `PythonClient.agentStart` 调用留 T2.6 接通。

### T2.5 验证（实测）

`mvn test` 9 个测试全绿：状态机迁移规则 5 项、执行槽 1 项、集成测试 3 项（Testcontainers MySQL + Flyway 从头重建 V1~V3）。集成测试覆盖 createRun 同事务落库 + 幂等命中/异摘要冲突 + 状态迁移写历史 + 终态锁定 + 计数上限强制。
