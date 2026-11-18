# API 说明（API）

> 对外 REST API（Java，127.0.0.1:8080）。错误响应统一 `{"code","message","details"}`；
> `code` 见 `backend/.../common/ErrorCode.java`。内部网关端点（`/internal/*`）仅供 Python 服务调用，带 `INTERNAL_TOKEN`。
> 请求体格式错误返回 400，未定义路由返回 404，依赖服务连接失败或超时返回 503。

## 1. 合同 `/api/contracts`

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/import` | 文件（DOCX/PDF，Base64）与粘贴文本二选一，同时提交返回 400。成功返回 `{contractId, versionId}` |
| GET | `/{id}` | 合同详情 + 版本列表 |
| GET | `/{id}/versions/{vid}` | 版本详情 + 块 |
| POST | `/{id}/versions/{vid}/confirmations` | 正文/主体确认（CONTENT/PARTY，幂等） |
| POST | `/{id}/versions/{vid}/export` | 导出 DOCX（严格回读比对，PASSED 才返回文件） |

## 2. 审查 `/api/reviews`

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/` | 创建审查运行（返回 runId） |
| GET | `/{id}/result` | 五项审查结果 + 修改候选 |
| POST | `/{id}/decision` | 提交修改决定（接受候选→子版本，全拒/无候选→无内容变更完成） |

## 3. 问答 `/api/questions`

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/` | 创建问答运行（范围校验 + 幂等；返回 runId） |
| GET | `/{id}/result` | 问答业务结果（ANSWERED/INSUFFICIENT/NEEDS_INFO/FAILED）+ 引用 |

## 4. 知识 `/api/knowledge`

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/sources` | 登记知识来源 |
| GET | `/sources/{id}` | 来源详情 |
| POST | `/snapshots/import` | 导入快照（Python 切分草案 → PENDING_VERIFICATION，幂等） |
| GET | `/snapshots/{id}` | 快照详情 + chunk 草案 |
| POST | `/snapshots/{id}/submit` | 提交核验（PENDING_VERIFICATION→PENDING_REVIEW） |
| POST | `/snapshots/{id}/approve` | 发布待复核快照并加入指定 DRAFT 版本 |
| POST | `/snapshots/{id}/reject` | 拒绝（→REJECTED，必写原因） |
| POST | `/versions` | 创建 DRAFT 版本，发布选中的待复核快照，并可纳入已发布快照 |
| GET | `/versions/{id}` | 版本详情 + 成员 |
| POST | `/versions/{id}/build` | 构建索引（DRAFT 或 FAILED → BUILDING → VALIDATED 或 FAILED） |
| POST | `/versions/{id}/activate` | 激活（旧 ACTIVE→RETIRED，新→ACTIVE） |
| POST | `/retrieve` | 知识库检索（F2，融合召回） |
| POST | `/sources/check` | 手动触发来源监测（模拟，NO_CHANGE/CHANGED/FAILED） |
| POST | `/sources/{sourceCode}/simulate-change` | 模拟来源变化（SIMULATED，生成待核验快照） |

## 5. 运行 `/api/runs`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/{id}` | 运行详情（五要素 + 计数 + 费用 + 状态） |
| GET | `/{id}/events` | 按时间返回状态变更、工具调用尝试和补查事件 |
| GET | `/{id}/calls` | 外部调用记录（模型/MCP/网页） |
| POST | `/{id}/recover` | 重启恢复（按状态分场景） |
| POST | `/{runId}/calls/{callId}/manual-review` | 发送不明调用人工核对（三结论闭环） |

人工核对请求字段为 `operator`、`vendorBasis`、`requestSha256`、`conclusion`，模型调用可另带 `modelResponse`（供应商返回的完整 JSON，含 `choices[0].message` 和 `usage`）。

- `CONFIRMED_DONE` 缺少实际响应时仅记录核对依据，返回 `responseRequired: true`；调用继续 `UNCERTAIN`、运行继续 `PENDING`，保留预算预留。
- 提交有效模型响应后才写入 `DONE`，按同一模型适配器计算用量与费用，并从检查点继续。消息须为带合法 `tool_calls` 的 assistant 消息；无效响应返回校验错误且不改变调用或预算。
- `CONFIRMED_NOT_SENT` 释放预留并终止运行；`INCONCLUSIVE` 保持待核对。当前尚不支持回填 MCP/网页原始响应，此类缺失结果保持待核对，不使用占位内容恢复或自动重发。

## 6. 内部端点（Java → Python，`/internal/*`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/internal/parse` | 文档解析（normal/strict） |
| POST | `/internal/export-docx` | 导出 DOCX |
| POST | `/internal/parse-knowledge` | 知识资料解析 + 切分草案 |
| POST | `/internal/kb/chunk` `/internal/kb/build` `/internal/kb/validate` | 切分 / 构建 / 抽样对账 |
| POST | `/internal/contract/build` | 合同版本索引构建 |
| POST | `/internal/retrieve` | 检索（F2，向量+BM25 RRF 融合） |
| POST | `/internal/read-reference` | 完整条文/段落补读 |
| POST | `/internal/validate-review` `/internal/validate-answer` | 结果结构校验 |
| POST | `/internal/agent/start` `/resume` `/status` | Agent 编排 |

## 7. 内部网关（Python → Java，`/internal/gateway/*`）

| 路径 | 说明 |
|---|---|
| `/internal/gateway/run/{runId}/context` | 运行上下文（五要素 + document + 允许工具清单） |
| `/internal/gateway/model/call` | 模型单次调用（claim/预算/去重/状态流转） |
| `/internal/gateway/tools/execute` | 工具执行（授权 + 计数 + 数据访问 + 审计） |
| `/internal/gateway/review/apply-decision` | 修改决定幂等落库 |

> 契约交叉校验见 `shared/compat_check.py`（v1/v2/v3）。
