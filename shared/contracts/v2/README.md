# 契约 v2（F2 · 阶段③ 本地 RAG / 知识库）

冻结日期：2026年11月04日。在 v1（F1）基础上新增知识库与检索内部接口，仅 127.0.0.1 内部网络，携带 `INTERNAL_TOKEN`。

- **Java → Python**（Python FastAPI 提供，`http://127.0.0.1:8100`）
- **Python → Java**（Java Spring Boot 提供，`http://127.0.0.1:8080`）

## 1. 字段命名约定（与 v1 一致）

| 层级 | 约定 | 示例 |
|---|---|---|
| 接口请求/响应**顶层字段** | camelCase | `kbVersionId`、`versionLabel`、`embeddingModel`、`sampleChunks`、`kbVersionLabel`、`contractVersionIds`、`topK`、`referenceId`、`sourceType` |
| 领域对象（Document / KnowledgeDocument / chunk 草案） | snake_case | `content_sha256`、`chunk_id`、`char_start`、`article_no` |

错误响应统一为 `{"code","message","details"}`；`code` 为稳定英文错误码（见 §4）。

## 2. 知识资料领域对象

### KnowledgeDocument（parse-knowledge 响应，落库前草案）

```json
{
  "title": "中华人民共和国劳动合同法（节选）",
  "content": "第一条 …\n第二条 …",
  "content_sha256": "9f86d081…0f00a08",
  "chunks": [
    {"chunk_id": "c0001", "text": "第一条 …", "char_start": 0, "char_end": 14,
     "chunk_type": "ARTICLE", "article_no": "第一条"}
  ]
}
```

- `content_sha256` = 原文（`content`）的 SHA-256 hex；`chunks` 1–10000 个。
- `chunk_type ∈ {ARTICLE, SECTION, PARAGRAPH, HANDBOOK_ITEM}`；`article_no` 仅条文类非空。

### 索引 chunk（kb/build 请求内嵌，Java 组装后传入）

```json
{"docId": "<snapshotId>:<chunkId>", "text": "…", "sourceType": "LAW",
 "sourceId": "<UUID>", "chunkId": "c0001", "articleNo": "第一条", "charStart": 0, "charEnd": 14}
```

`docId = snapshotId:chunkId` 为跨索引↔MySQL 反查的稳定键。

## 3. 接口清单（v2 新增）

### 3.1 Java → Python

| 接口 | 请求 | 成功响应 | 错误码 |
|---|---|---|---|
| `POST /internal/parse-knowledge` | `{title, content, sourceType}` | KnowledgeDocument | PARSE_ERROR |
| `POST /internal/kb/chunk` | `{content, sourceType, chunkConfig}` | `{chunks: [{chunkId, text, charStart, charEnd, chunkType, articleNo}]}` | — |
| `POST /internal/kb/build` | `{kbVersionId, versionLabel, embeddingModel, embeddingModelVersion, chunks}` | `{collection, chunkCount, degraded}` | INTERNAL_ERROR |
| `POST /internal/kb/validate` | `{kbVersionId, versionLabel, sampleChunks}` | `{validationStatus, details}` | INTERNAL_ERROR |
| `POST /internal/retrieve` | `{query, scope, kbVersionLabel, contractVersionIds, topK}` | `{hits: [{docId, score}]}` | VALIDATION_ERROR / INTERNAL_ERROR |

- `sourceType ∈ {LAW, ADMINISTRATIVE_REGULATION, JUDICIAL_INTERPRETATION, COMMERCIAL_HANDBOOK, OTHER}`，决定切分方式。
- `retrieve.scope ∈ {kb, contract}`；`scope=kb` 必须给 `kbVersionLabel`，`scope=contract` 必须给 `contractVersionIds`。
- `kb/chunk` 为预留切分端点（阶段③ T3.3，Java 当前经 `parse-knowledge` 取草案、`assembleChunks` 落库，暂未调用本端点）。

### 3.2 Python → Java

| 接口 | 请求 | 成功响应 | 错误码 |
|---|---|---|---|
| `POST /internal/gateway/knowledge/reference` | `{referenceId, scope}` | `{referenceId, snapshotId, chunkId, articleNo, title, text}` | VALIDATION_ERROR / NOT_FOUND |

`referenceId = snapshotId:chunkId`；`scope` 当前仅 `kb`。Java 侧按 `articleNo` 补全整条条文文本，无条文号时回退该 chunk 文本。

## 4. 稳定错误码（v2 新增）

| code | 含义 | 域 |
|---|---|---|
| GATEWAY_UNREACHABLE | Python → Java 网关不可达（HTTP 连接失败） | read-reference |

其余错误码沿用 v1 §4：`PARSE_ERROR` / `VALIDATION_ERROR` / `INTERNAL_ERROR` / `NOT_FOUND` 等。

## 5. 变更纪律

- v1（F1）契约继续有效，`compat_check.py --version v1` 单向校验不变。
- v2 新增字段/接口/错误码后，须同步 Java 侧 `ErrorCode`、`ApiError` 与 Python 侧 `gateway_client`/`api/main.py`，并重跑 `compat_check.py --version v1,v2`。
