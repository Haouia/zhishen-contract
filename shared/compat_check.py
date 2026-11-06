"""契约交叉校验（compat_check）。

校验 shared/contracts/<version> 下的双向样例：
1. Java→Python 样例：请求/响应能被 Python 侧 pydantic 模型验证；真实数据 validate_review 通过。
2. Python→Java 样例：请求/响应顶层字段与错误码符合契约。
3. 错误码一致性：样例中的 code 均在契约 §4 清单内。

用法：cd python-service && uv run python ../shared/compat_check.py --version v1
"""

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "python-service"))

from contract_service.schema import (  # noqa: E402
    Answer,
    Document,
    KnowledgeDocument,
    Review,
    validate_answer,
    validate_review,
)
from contract_service.tools import RetrieveArgs  # noqa: E402

# 契约 §4 稳定错误码清单
ERROR_CODES = {
    "FILE_TOO_LARGE", "PAGE_LIMIT", "TEXT_LIMIT", "ENCRYPTED", "SCANNED",
    "UNSUPPORTED_REVISIONS", "PARSE_ERROR", "VALIDATION_ERROR",
    "CALL_CONFLICT", "UNCERTAIN_CALL", "BUDGET_EXCEEDED", "SAMPLE_NOT_BOUND", "MODEL_DISABLED",
    "TOOL_NOT_ALLOWED", "TOOL_DISABLED", "LIMIT_EXCEEDED",
    "NOT_FOUND", "INTERNAL_ERROR", "NOT_IMPLEMENTED",
    "GATEWAY_UNREACHABLE",
    # 阶段⑤ T5.2 法律 MCP 补查错误分类（不阻塞本地问答）
    "MCP_AUTH", "MCP_RATE_LIMIT", "MCP_TIMEOUT", "MCP_SCHEMA_CHANGED",
    "MCP_NO_CONTENT", "MCP_UNAVAILABLE",
}


def load_json(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))


def check(ok: bool, msg: str):
    if not ok:
        raise AssertionError(msg)
    print(f"  [OK] {msg}")


def check_java_to_python(v1: Path):
    print("[Java → Python]")
    j2p = v1 / "java-to-python"

    health = load_json(j2p / "health-response.json")
    check(health["status"] == "UP", "health-response.status == UP")

    req = load_json(j2p / "parse-request.json")
    check(set(req) == {"name", "dataBase64"}, "parse-request 顶层字段 {name, dataBase64}")

    doc = Document.model_validate(load_json(j2p / "parse-response.json"))
    check(len(doc.blocks) >= 1 and doc.sha256, "parse-response 是合法 Document（含 blocks 与 sha256）")

    err = load_json(j2p / "parse-error-too-large.json")
    check(err["code"] == "FILE_TOO_LARGE", "parse-error 错误码 FILE_TOO_LARGE")

    exp_req = load_json(j2p / "export-docx-request.json")
    check(set(exp_req) == {"text"}, "export-docx-request 顶层字段 {text}")

    v_req = load_json(j2p / "validate-review-request.json")
    check(set(v_req) == {"review", "document", "seen"}, "validate-review-request 顶层字段 {review, document, seen}")
    Review.model_validate(v_req["review"])
    Document.model_validate(v_req["document"])
    # 真实数据交叉校验：dev-01 report + document + 全块 seen 应通过
    result = validate_review(v_req["review"], Document.model_validate(v_req["document"]), set(v_req["seen"]))
    check(len(result.findings) == 5, "validate-review 真实数据通过（5 项发现）")

    v_resp = load_json(j2p / "validate-review-response.json")
    Review.model_validate(v_resp)
    check(True, "validate-review-response 是合法 Review")

    v_err = load_json(j2p / "validate-review-error.json")
    check(v_err["code"] == "VALIDATION_ERROR", "validate-review-error 错误码 VALIDATION_ERROR")

    for name in ("agent-start-request.json", "agent-resume-request.json"):
        a = load_json(j2p / name)
        check("runId" in a, f"{name} 含 runId")


def check_python_to_java(v1: Path):
    print("[Python → Java]")
    p2j = v1 / "python-to-java"

    ctx = load_json(p2j / "context-response.json")
    required = {"runId", "contractVersionId", "knowledgeBaseVersionId", "ruleVersionId",
                "modelId", "queryDate", "document", "allowedTools", "limits"}
    check(required <= set(ctx), "context-response 含五要素 + document + allowedTools + limits")
    Document.model_validate(ctx["document"])
    check(set(ctx["limits"]) == {"modelRounds", "toolCalls", "structureRetries", "searches", "fetches"},
          "limits 五计数上限齐全")

    mc_req = load_json(p2j / "model-call-request.json")
    check(set(mc_req) == {"runId", "stepNo", "messages", "tools"}, "model-call-request 顶层字段齐全")

    mc_resp = load_json(p2j / "model-call-response.json")
    check(set(mc_resp) == {"message", "usage", "model"}, "model-call-response 顶层字段 {message, usage, model}")

    mc_err = load_json(p2j / "model-call-error-conflict.json")
    check(mc_err["code"] == "CALL_CONFLICT", "model-call-error 错误码 CALL_CONFLICT")

    te_req = load_json(p2j / "tools-execute-request.json")
    check(set(te_req) == {"runId", "tool", "arguments"}, "tools-execute-request 顶层字段齐全")

    te_resp = load_json(p2j / "tools-execute-response.json")
    check("blocks" in te_resp, "tools-execute-response（read_contract_blocks）含 blocks")

    te_err = load_json(p2j / "tools-execute-error-disabled.json")
    check(te_err["code"] == "TOOL_DISABLED", "tools-execute-error 错误码 TOOL_DISABLED")


def check_v2(v2: Path):
    """契约 v2（阶段③ 知识库/RAG）交叉校验。"""
    print("[v2 · Java → Python]")
    j2p = v2 / "java-to-python"

    req = load_json(j2p / "parse-knowledge-request.json")
    check(set(req) == {"title", "content", "sourceType"},
          "parse-knowledge-request 顶层字段 {title, content, sourceType}")

    doc = KnowledgeDocument.model_validate(load_json(j2p / "parse-knowledge-response.json"))
    check(len(doc.chunks) >= 1 and doc.content_sha256,
          "parse-knowledge-response 是合法 KnowledgeDocument（含 chunks 与 content_sha256）")

    b_req = load_json(j2p / "kb-build-request.json")
    check(set(b_req) == {"kbVersionId", "versionLabel", "embeddingModel", "embeddingModelVersion", "chunks"},
          "kb-build-request 顶层字段齐全")
    check(all("docId" in c and "text" in c for c in b_req["chunks"]),
          "kb-build-request chunks 元素含 docId/text")

    b_resp = load_json(j2p / "kb-build-response.json")
    check(set(b_resp) == {"collection", "chunkCount", "degraded"},
          "kb-build-response 顶层字段 {collection, chunkCount, degraded}")

    v_req = load_json(j2p / "kb-validate-request.json")
    check(set(v_req) == {"kbVersionId", "versionLabel", "sampleChunks"},
          "kb-validate-request 顶层字段 {kbVersionId, versionLabel, sampleChunks}")

    v_resp = load_json(j2p / "kb-validate-response.json")
    check(v_resp["validationStatus"] in {"PASSED", "FAILED"},
          "kb-validate-response.validationStatus ∈ {PASSED, FAILED}")

    r_req = load_json(j2p / "retrieve-request.json")
    check(set(r_req) == {"query", "scope", "kbVersionLabel", "contractVersionIds", "topK"},
          "retrieve-request 顶层字段 {query, scope, kbVersionLabel, contractVersionIds, topK}")

    r_resp = load_json(j2p / "retrieve-response.json")
    check("hits" in r_resp and all(set(h) == {"docId", "score"} for h in r_resp["hits"]),
          "retrieve-response hits 元素 {docId, score}")

    r_err = load_json(j2p / "retrieve-error.json")
    check(r_err["code"] == "VALIDATION_ERROR", "retrieve-error 错误码 VALIDATION_ERROR")

    print("[v2 · Python → Java]")
    p2j = v2 / "python-to-java"

    ref_req = load_json(p2j / "knowledge-reference-request.json")
    check(set(ref_req) == {"referenceId", "scope"},
          "knowledge-reference-request 顶层字段 {referenceId, scope}")

    ref_resp = load_json(p2j / "knowledge-reference-response.json")
    required = {"referenceId", "snapshotId", "chunkId", "articleNo", "title", "text"}
    check(required <= set(ref_resp),
          "knowledge-reference-response 含 referenceId/snapshotId/chunkId/articleNo/title/text")

    ref_err = load_json(p2j / "knowledge-reference-error.json")
    check(ref_err["code"] == "VALIDATION_ERROR", "knowledge-reference-error 错误码 VALIDATION_ERROR")


# v3（F3）QUESTION 任务授权清单（与 Java ToolAllowlist / Python tools.QUESTION_TOOL_NAMES 对齐；
# 阶段⑤ T5.2 起新增法律 MCP 补查两工具 search_legal_references / get_legal_reference）
QUESTION_TOOLS = ["read_contract_blocks", "search_contract", "retrieve_knowledge",
                  "search_contract_history", "read_reference", "submit_answer",
                  "search_legal_references", "get_legal_reference"]


def check_v3(v3: Path):
    """契约 v3（阶段④ 问答流程 / 合同索引）交叉校验。"""
    print("[v3 · Java → Python]")
    j2p = v3 / "java-to-python"

    va_req = load_json(j2p / "validate-answer-request.json")
    check(set(va_req) == {"answer"}, "validate-answer-request 顶层字段 {answer}")
    Answer.model_validate(va_req["answer"])
    result = validate_answer(va_req["answer"])
    check(result.business_status == "ANSWERED" and len(result.citations) == 1,
          "validate-answer 真实数据通过（ANSWERED 含 1 条引用）")

    va_resp = load_json(j2p / "validate-answer-response.json")
    Answer.model_validate(va_resp)
    check(True, "validate-answer-response 是合法 Answer")

    va_err = load_json(j2p / "validate-answer-error.json")
    check(va_err["code"] == "VALIDATION_ERROR", "validate-answer-error 错误码 VALIDATION_ERROR")

    cb_req = load_json(j2p / "contract-build-request.json")
    check(set(cb_req) == {"versionId", "blocks"}, "contract-build-request 顶层字段 {versionId, blocks}")
    check(all({"docId", "text", "versionId", "blockId", "seqNo"} <= set(b) for b in cb_req["blocks"]),
          "contract-build-request blocks 元素含 docId/text/versionId/blockId/seqNo")

    cb_resp = load_json(j2p / "contract-build-response.json")
    check(set(cb_resp) == {"collection", "chunkCount", "degraded"},
          "contract-build-response 顶层字段 {collection, chunkCount, degraded}")

    print("[v3 · Python → Java]")
    p2j = v3 / "python-to-java"

    ctx = load_json(p2j / "context-response-question.json")
    check(ctx["runType"] == "QUESTION", "context-response runType == QUESTION")
    q = ctx["question"]
    check(set(q) == {"questionText", "scopeMode", "relatedRunId", "contractVersionIds"},
          "question 字段含 questionText/scopeMode/relatedRunId/contractVersionIds")
    check("document" not in ctx, "QUESTION 上下文不含 document（合同版本为空）")
    check(ctx["allowedTools"] == QUESTION_TOOLS, "allowedTools == QUESTION 授权清单")

    tk_req = load_json(p2j / "tools-execute-retrieve-knowledge-request.json")
    check(set(tk_req) == {"runId", "tool", "arguments"},
          "retrieve-knowledge-request 顶层字段 {runId, tool, arguments}")
    check(tk_req["tool"] == "retrieve_knowledge", "tool == retrieve_knowledge")
    RetrieveArgs.model_validate(tk_req["arguments"])

    tk_resp = load_json(p2j / "tools-execute-retrieve-knowledge-response.json")
    check("hits" in tk_resp and all("docId" in h and "score" in h for h in tk_resp["hits"]),
          "retrieve-knowledge-response hits 元素含 docId/score")

    sa_req = load_json(p2j / "tools-execute-submit-answer-request.json")
    check(sa_req["tool"] == "submit_answer", "tool == submit_answer")
    Answer.model_validate(sa_req["arguments"])

    sa_resp = load_json(p2j / "tools-execute-submit-answer-response.json")
    Answer.model_validate(sa_resp)
    check(True, "submit-answer-response 是合法 Answer")

    na_err = load_json(p2j / "tools-execute-error-not-allowed.json")
    check(na_err["code"] == "TOOL_NOT_ALLOWED", "tools-execute-error 错误码 TOOL_NOT_ALLOWED")


def check_error_codes(v1: Path):
    print("[错误码一致性]")
    seen = set()
    for p in v1.rglob("*.json"):
        data = load_json(p)
        if isinstance(data, dict) and "code" in data:
            seen.add(data["code"])
    unknown = seen - ERROR_CODES
    check(not unknown, f"样例错误码均已在契约清单内（未知：{unknown or '无'}）")
    check(True, f"样例覆盖 {len(seen)} 个错误码")


def main():
    parser = argparse.ArgumentParser(description="契约交叉校验")
    parser.add_argument("--version", default="v1",
                        help="契约版本目录名，逗号分隔多个（如 v1,v2；默认 v1）")
    args = parser.parse_args()

    versions = [v.strip() for v in args.version.split(",") if v.strip()]
    for version in versions:
        vdir = ROOT / "shared" / "contracts" / version
        if not vdir.is_dir():
            raise SystemExit(f"契约目录不存在：{vdir}")

        if version == "v1":
            check_java_to_python(vdir)
            check_python_to_java(vdir)
        elif version == "v2":
            check_v2(vdir)
        elif version == "v3":
            check_v3(vdir)
        else:
            raise SystemExit(f"未知契约版本：{version}（仅支持 v1 / v2 / v3）")

        check_error_codes(vdir)
        print(f"\ncompat_check {version} 交叉校验 PASS")
    print(f"\ncompat_check 全部版本（{args.version}）交叉校验 PASS")


if __name__ == "__main__":
    main()
