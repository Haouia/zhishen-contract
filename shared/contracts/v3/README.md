# 契约 v3（F3 · 阶段④ 问答流程 / 合同索引）

冻结日期：2026年11月05日。在 v2（F2）基础上新增问答流程与合同历史检索索引的内部接口，仅 127.0.0.1 内部网络，携带 `INTERNAL_TOKEN`。

- **Java → Python**（Python FastAPI 提供，`http://127.0.0.1:8100`）
- **Python → Java**（Java Spring Boot 提供，`http://127.0.0.1:8080`）

## 1. 字段命名约定（与 v1/v2 一致）

| 层级 | 约定 | 示例 |
|---|---|---|
| 接口请求/响应**顶层字段** | camelCase | `versionId`、`blocks`、`allowedTools`、`contractVersionIds`、`top_k`（工具参数） |
| 领域对象（Answer / AnswerCitation） | snake_case | `business_status`、`answer_text`、`insufficient_reason`、`needed_info`、`failure_reason`、`doc_id` |

错误响应统一为 `{"code","message","details"}`；`code` 为稳定英文错误码（见 §4）。

## 2. 问答结果领域对象

### Answer（validate-answer 请求/响应，submit_answer 工具参数）

```json
{
  "business_status": "ANSWERED",
  "answer_text": "付款条件存在风险：……",
  "insufficient_reason": null,
  "needed_info": null,
  "failure_reason": null,
  "citations": [{"doc_id": "snap-labor:0001", "quote": "……"}]
}
```

- `business_status ∈ {ANSWERED, INSUFFICIENT, NEEDS_INFO, FAILED}`，各状态必填字段：
  - `ANSWERED` → `answer_text` + ≥1 条 `citations`；
  - `INSUFFICIENT` → `insufficient_reason`（允许零引用，但不得声称「合同中不存在」）；
  - `NEEDS_INFO` → `needed_info`；
  - `FAILED` → `failure_reason`（Java 侧映射 run FAILED）。
- `citations` 0–20 条；`doc_id` 形如 `snapshotId:chunkId`（知识）或 `versionId:blockId`（合同）。

## 3. 接口清单（v3 新增）

### 3.1 Java → Python

| 接口 | 请求 | 成功响应 | 错误码 |
|---|---|---|---|
| `POST /internal/validate-answer` | `{answer: Answer}` | Answer（`model_dump`） | VALIDATION_ERROR |
| `POST /internal/contract/build` | `{versionId, blocks}` | `{collection, chunkCount, degraded}` | INTERNAL_ERROR |

- `contract/build` 的 `blocks` 元素：`{docId, text, versionId, blockId, seqNo}`，`docId = versionId:blockId` 保证跨版本融合召回全局唯一且可反查定位。
- `validate-answer` 只做结构快校验（业务状态 vs 必填字段）；引用可定位性由 Java 落库复验（权威闸门）。

### 3.2 Python → Java

| 接口 | 请求 | 成功响应 | 错误码 |
|---|---|---|---|
| `POST /internal/gateway/run/{runId}/context` | `{}` | 五要素 + `question`（或 `document`）+ allowedTools + limits | NOT_FOUND |
| `POST /internal/gateway/tools/execute` | `{runId, tool, arguments}` | 工具结果（见 §5） | TOOL_NOT_ALLOWED / LIMIT_EXCEEDED / TOOL_DISABLED |

- `runType=QUESTION` 时上下文**不含** `document`（`contractVersionId` 为空），改为 `question` 字段：
  `{questionText, scopeMode, relatedRunId, contractVersionIds}`；范围由 `question_task_contract` 固定。
- `allowedTools` 按 `run_type` 授权：QUESTION 为
  `[read_contract_blocks, search_contract, retrieve_knowledge, search_contract_history, read_reference, submit_answer, search_legal_references, get_legal_reference]`；
  REVIEW 为 `[read_contract_blocks, search_contract, get_review_rules, submit_review, retrieve_knowledge, read_reference]`。

## 4. 稳定错误码（v3 沿用，无新增）

本阶段沿用 v1 §4 清单，无新增错误码；`TOOL_NOT_ALLOWED`（清单内但当前任务不可用）与 `TOOL_DISABLED`（阶段⑤官方网页补查两工具整体禁用）语义在 v3 问答流程中首次正式区分。阶段⑤ T5.2 起，法律 MCP 补查两工具（search_legal_references / get_legal_reference）进入 QUESTION 授权清单，并新增 MCP 错误码 MCP_AUTH / MCP_RATE_LIMIT / MCP_TIMEOUT / MCP_SCHEMA_CHANGED / MCP_NO_CONTENT / MCP_UNAVAILABLE（不阻塞本地问答）。

## 5. 问答工具执行（v3 新增 4 个问答工具）

| 工具 | 参数 | 返回 |
|---|---|---|
| `retrieve_knowledge` | `{query, top_k}` | `{hits: [{docId, score, sourceType, sourceId, title, chunkId, articleNo, text}]}` |
| `search_contract_history` | `{query, top_k}` | `{hits: [{docId, score, versionId, blockId, text, source}]}` |
| `read_reference` | `{reference_id, scope}` | kb：`{referenceId, snapshotId, chunkId, articleNo, title, text}`；contract：`{referenceId, versionId, blockId, text, source}` |
| `submit_answer` | Answer | 校验后的 Answer（内部经 Java→Python validate-answer） |

`retrieve_knowledge` 检索 `run` 绑定的知识库版本；`search_contract_history` 仅检索 `question_task_contract` 选定的历史合同版本（未选合同零泄漏）。

## 6. 变更纪律

- v1/v2 契约继续有效，`compat_check.py --version v1,v2` 单向校验不变。
- v3 新增字段/接口/工具后，须同步 Java 侧 `ErrorCode`、`ToolAllowlist`、`ToolGatewayService` 与 Python 侧 `schema.py`、`tools.py`、`api/main.py`、`agent.py`，并重跑 `compat_check.py --version v1,v2,v3`。
