# 契约 v1（F1）

冻结日期：2026年11月04日。定义 Java ↔ Python 双向内部接口（仅 127.0.0.1 内部网络，携带 `INTERNAL_TOKEN`）。

- **Java → Python**（Python FastAPI 提供，`http://127.0.0.1:8100`）
- **Python → Java**（Java Spring Boot 提供，`http://127.0.0.1:8080`）

## 1. 字段命名约定

| 层级 | 约定 | 示例 |
|---|---|---|
| 接口请求/响应**顶层字段** | camelCase | `dataBase64`、`runId`、`stepNo`、`allowedTools` |
| Document / Review 领域对象 | snake_case（Python pydantic 原生，阶段①样本已冻结） | `rule_id`、`block_id`、`source_sha256`、`sha256` |

错误响应统一为 `{"code","message","details"}`；`code` 为稳定英文错误码（见 §4）。

## 2. 共享数据结构

### Document（parse 响应 / validate 请求内嵌）

```json
{
  "name": "dev-01.docx",
  "format": "docx",
  "blocks": [{"id": "p0001", "text": "…", "source": "正文段落 1", "page": null}],
  "sha256": "8e425ad8…af288ad",
  "warnings": ["…"]
}
```

- `format ∈ {text, docx, pdf}`；`blocks` 1–1000 个；`block.id` 形如 `p0001`；`page` 可空（仅 PDF）。
- `sha256` = 正文（`\n`.join(blocks.text)）的 SHA-256 hex。

### Review（validate 请求/响应，submit_review 工具参数）

```json
{
  "findings": [
    {"rule_id": "PAYMENT", "status": "RISK", "explanation": "…",
     "evidence": [{"block_id": "p0003", "quote": "…"}]}
  ],
  "revisions": [
    {"id": "rev-1", "rule_id": "PAYMENT", "operation": "replace", "block_id": "p0003",
     "original": "…", "replacement": "…", "reason": "…", "source_sha256": "…"}
  ]
}
```

- `findings` 恰好 5 项，`rule_id` 覆盖 PAYMENT/DELIVERY/ACCEPTANCE/IP/LIABILITY 各一次。
- `status ∈ {RISK, MISSING, NO_ISSUE, UNCERTAIN}`；`operation ∈ {replace, insert_after}`。

## 3. 接口清单

### 3.1 Java → Python

| 接口 | 请求 | 成功响应 | 错误码 |
|---|---|---|---|
| `GET /internal/health` | — | `{"status":"UP","service":"contract-service"}` | — |
| `POST /internal/parse` | `{name, dataBase64}` | Document | FILE_TOO_LARGE / PAGE_LIMIT / TEXT_LIMIT / ENCRYPTED / SCANNED / UNSUPPORTED_REVISIONS / PARSE_ERROR |
| `POST /internal/export-docx` | `{text}` | `{dataBase64}` | PARSE_ERROR |
| `POST /internal/validate-review` | `{review, document, seen}` | Review | VALIDATION_ERROR |
| `POST /internal/agent/start` | `{runId}` | 同步返回 INTERRUPTED/COMPLETED/FAILED 或 PENDING 暂停状态；已有检查点时继续执行 | 见 §4 |
| `POST /internal/agent/resume` | `{runId, accepted}` | 结果版本号 | 见 §4 |
| `GET /internal/agent/status` | `?run_id=` | 运行状态 | NOT_FOUND |

约定：`agent/start` 线程池容量=2 与 Java 执行槽对齐；`thread_id=runId` 幂等（重入不重复执行）。

### 3.2 Python → Java

| 接口 | 请求 | 成功响应 | 错误码 |
|---|---|---|---|
| `POST /internal/gateway/run/{runId}/context` | `{}` | 固定五要素 + document + allowedTools + limits | NOT_FOUND |
| `POST /internal/gateway/model/call` | `{runId, stepNo, messages, tools}` | `{message, usage, model}` | CALL_CONFLICT / UNCERTAIN_CALL / BUDGET_EXCEEDED / SAMPLE_NOT_BOUND / MODEL_DISABLED |
| `POST /internal/gateway/tools/execute` | `{runId, tool, arguments}` | 工具结果（见 §5） | TOOL_NOT_ALLOWED / LIMIT_EXCEEDED / TOOL_DISABLED |

context 响应（五要素）：

```json
{
  "runId": "…", "contractVersionId": "…", "knowledgeBaseVersionId": "…",
  "ruleVersionId": "…", "modelId": "…", "queryDate": "2026-11-04",
  "document": {Document},
  "allowedTools": ["read_contract_blocks", "search_contract", "get_review_rules", "submit_review"],
  "limits": {"modelRounds": 8, "toolCalls": 16, "structureRetries": 1, "searches": 2, "fetches": 3}
}
```

## 4. 稳定错误码

| code | 含义 | 域 |
|---|---|---|
| FILE_TOO_LARGE | 文件 >10 MiB | parse |
| PAGE_LIMIT | PDF >30 页 | parse |
| TEXT_LIMIT | 正文 >20,000 字符 | parse |
| ENCRYPTED | 加密 PDF | parse |
| SCANNED | 扫描件/无文本层 | parse |
| UNSUPPORTED_REVISIONS | 含未处理修订 | parse |
| PARSE_ERROR | 其他解析失败 | parse/export |
| VALIDATION_ERROR | 审查结果校验失败 | validate |
| CALL_CONFLICT | 同步骤号异指纹，拒绝复用 | model/call |
| UNCERTAIN_CALL | 发送结果不明，转人工核对 | model/call |
| BUDGET_EXCEEDED | 预算不足未发送 | model/call |
| SAMPLE_NOT_BOUND | 非绑定样本 OFFLINE 被拒 | model/call |
| MODEL_DISABLED | 模型禁用 | model/call |
| TOOL_NOT_ALLOWED | 工具不在授权清单 | tools/execute |
| TOOL_DISABLED | 工具禁用（非 v1 四工具） | tools/execute |
| LIMIT_EXCEEDED | 计数达到上限 | tools/execute |
| NOT_FOUND | 资源不存在 | 通用 |
| INTERNAL_ERROR | 内部错误 | 通用 |

## 5. 工具执行（v1 仅 4 个审查工具）

| 工具 | 参数 | 返回 |
|---|---|---|
| `read_contract_blocks` | `{block_ids: [str]}` | `{blocks: [Block]}` |
| `search_contract` | `{query: str}` | `{blocks: [Block]}`（≤30） |
| `get_review_rules` | `{rule_ids: [RuleId]}` | rules 对象 |
| `submit_review` | Review | 校验后的 Review（内部经 Java→Python validate-review） |

其余工具（问答/补查/导出等）在 v1 返回 `TOOL_DISABLED`。

## 6. 变更纪律

F1 契约冻结后，任何字段增删/改名/错误码变更须：
1. 升级契约版本（v2），更新本 README 与双向样例；
2. 同步 Java 侧 `ErrorCode`、`ApiError` 与 Python 侧 `gateway_client`/`api/main.py`；
3. 重跑 `shared/compat_check.py --version v1`（及新版本）确认双向样例兼容。
