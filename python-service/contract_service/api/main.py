"""FastAPI 内部服务入口（Java → Python，127.0.0.1:8100）。

契约 F1（T2.4）：parse / export-docx / validate-review / agent start|resume|status / health。
错误响应统一为 ``{"code","message","details"}``，与 Java 侧 ApiError 对齐。
"""

import base64
import hmac
import logging
import os

from fastapi import FastAPI, HTTPException, Request
from fastapi.encoders import jsonable_encoder
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field, ValidationError
from starlette.exceptions import HTTPException as StarletteHTTPException

from ..documents import ParseError, export_docx, parse_document, parse_knowledge_text
from ..gateway_client import GatewayClient, GatewayError
from ..rag import builder, chunking
from ..rag.chroma_store import contract_collection, kb_collection
from ..schema import Document, Review, validate_answer, validate_review
from .. import agent

logger = logging.getLogger("contract_service")

app = FastAPI(title="contract-service", version="0.1.0")

# Java 网关客户端（供 agent 反向调用模型/工具/上下文）。
gateway = GatewayClient()

# ── 内部端点鉴权 ──────────────────────────────────────────────
# Java 侧 InternalTokenFilter 校验 /internal/gateway/*；本侧对称校验 /internal/*，
# 仅 /internal/health 免鉴权（Docker healthcheck 用 curl 无令牌）。
_INTERNAL_TOKEN = os.getenv("INTERNAL_TOKEN", "").strip()


def _bearer_matches(request: Request) -> bool:
    if not _INTERNAL_TOKEN:
        return True  # 未配置令牌（本地开发）不鉴权，与 Java 侧不发送 Bearer 对齐
    auth = request.headers.get("Authorization", "")
    return hmac.compare_digest(auth, f"Bearer {_INTERNAL_TOKEN}")


@app.middleware("http")
async def _internal_auth(request: Request, call_next):
    path = request.url.path
    if path.startswith("/internal/") and path != "/internal/health" and not _bearer_matches(request):
        return JSONResponse(status_code=401, content={
            "code": "UNAUTHORIZED",
            "message": "内部网关鉴权失败",
            "details": {},
        })
    return await call_next(request)


# ── 统一错误契约 {code,message,details} ─────────────────────
# 注意：FastAPI 默认会把 HTTPException(detail={...}) 包成 {"detail": {...}}，
# 覆盖 handler 后 Java 侧 asConflict 才能直接读到 code/message。


@app.exception_handler(StarletteHTTPException)
async def _http_exception_handler(request: Request, exc: StarletteHTTPException):
    detail = exc.detail
    if isinstance(detail, dict) and "code" in detail:
        return JSONResponse(status_code=exc.status_code, content={
            "code": detail["code"],
            "message": detail.get("message", ""),
            "details": detail.get("details") or {},
        })
    return JSONResponse(status_code=exc.status_code, content={
        "code": "INTERNAL_ERROR",
        "message": str(detail),
        "details": {},
    })


@app.exception_handler(RequestValidationError)
async def _validation_exception_handler(request: Request, exc: RequestValidationError):
    return JSONResponse(status_code=422, content={
        "code": "VALIDATION_ERROR",
        "message": "请求参数校验失败",
        "details": {"errors": jsonable_encoder(exc.errors())},
    })


@app.exception_handler(Exception)
async def _unhandled_exception_handler(request: Request, exc: Exception):
    logger.exception("未处理异常：%s %s", request.method, request.url.path)
    return JSONResponse(status_code=500, content={
        "code": "INTERNAL_ERROR",
        "message": "服务内部错误",
        "details": {},
    })

# ── 请求模型 ────────────────────────────────────────────────


class ParseRequest(BaseModel):
    name: str
    dataBase64: str = Field(min_length=1)
    normalize: str = "normal"  # normal | strict（导出回读比对用 strict）


class ExportRequest(BaseModel):
    text: str = Field(min_length=1)


class ValidateRequest(BaseModel):
    review: dict
    document: dict
    seen: list[str] = Field(default_factory=list)


class KnowledgeParseRequest(BaseModel):
    title: str = Field(min_length=1)
    content: str = Field(min_length=1)
    sourceType: str = Field(default="OTHER")


class KbChunkRequest(BaseModel):
    content: str = Field(min_length=1, max_length=500_000)
    sourceType: str = Field(default="OTHER")
    chunkConfig: dict = Field(default_factory=dict)


class KbBuildRequest(BaseModel):
    kbVersionId: str = Field(min_length=1)
    versionLabel: str = Field(min_length=1)
    embeddingModel: str
    embeddingModelVersion: str
    chunks: list[dict] = Field(min_length=1)


class KbValidateRequest(BaseModel):
    kbVersionId: str = Field(min_length=1)
    versionLabel: str = Field(min_length=1)
    sampleChunks: list[dict] = Field(min_length=1)


class ContractBuildRequest(BaseModel):
    versionId: str = Field(min_length=1)
    blocks: list[dict] = Field(min_length=1)


class RetrieveRequest(BaseModel):
    query: str = Field(min_length=1)
    scope: str  # kb | contract
    kbVersionLabel: str | None = None
    contractVersionIds: list[str] = Field(default_factory=list)
    topK: int = Field(default=5, ge=1, le=20)


class ReadReferenceRequest(BaseModel):
    referenceId: str = Field(min_length=1)
    scope: str  # kb | contract


class AgentStartRequest(BaseModel):
    runId: str = Field(min_length=1, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")


class AgentResumeRequest(AgentStartRequest):
    accepted: list[str] = Field(default_factory=list)


# 模块级检索器单例（懒加载，构建与检索共享嵌入器/Chroma）。
_retriever = None


def _get_retriever():
    global _retriever
    if _retriever is None:
        from ..rag.retriever import Retriever
        _retriever = Retriever(embedder=builder.get_embedder(), chroma=builder.get_chroma())
    return _retriever


def _fail(status: int, code: str, message: str) -> HTTPException:
    return HTTPException(status_code=status, detail={"code": code, "message": message, "details": {}})


def _gateway_fail(exc: GatewayError) -> HTTPException:
    """Java 网关业务错误透传原码；仅网关不可达映射 502。"""
    status = 502 if exc.code == "GATEWAY_UNREACHABLE" else 400
    return _fail(status, exc.code, exc.message)


# ── 路由 ────────────────────────────────────────────────────


@app.get("/internal/health")
def health():
    return {"status": "UP", "service": "contract-service"}


@app.post("/internal/parse")
def parse(req: ParseRequest):
    try:
        data = base64.b64decode(req.dataBase64, validate=True)
    except Exception:
        raise _fail(400, "PARSE_ERROR", "dataBase64 非法的 Base64 编码")
    try:
        doc = parse_document(req.name, data, normalize=req.normalize)
    except ParseError as exc:
        raise _fail(400, exc.code, str(exc))
    return doc.model_dump()


@app.post("/internal/export-docx")
def export(req: ExportRequest):
    try:
        content = export_docx(req.text)
    except ParseError as exc:
        raise _fail(400, exc.code, str(exc))
    return {"dataBase64": base64.b64encode(content).decode("ascii")}


@app.post("/internal/parse-knowledge")
def parse_knowledge(req: KnowledgeParseRequest):
    """知识资料解析与切分草案（阶段③ T3.1）。chunk 落库由 Java 侧完成。"""
    try:
        doc = parse_knowledge_text(req.title, req.content, req.sourceType)
    except ParseError as exc:
        raise _fail(400, exc.code, str(exc))
    return doc.model_dump()


@app.post("/internal/kb/chunk")
def kb_chunk(req: KbChunkRequest):
    """知识/合同文本切分草案（阶段③ T3.3 / M2-1 长段滑窗）。chunk 落库由 Java 侧完成。"""
    if req.sourceType in ("LAW", "ADMINISTRATIVE_REGULATION", "JUDICIAL_INTERPRETATION"):
        raw = chunking.chunk_regulation(req.content)
    elif req.sourceType == "COMMERCIAL_HANDBOOK":
        raw = chunking.split_handbook(req.content)
    else:
        raw = chunking.chunk_paragraphs(req.content, "SECTION")
    chunks = [{
        "chunkId": c.chunk_id,
        "text": c.text,
        "charStart": c.char_start,
        "charEnd": c.char_end,
        "chunkType": c.chunk_type,
        "articleNo": c.article_no,
        "tokenCount": c.token_count,
    } for c in raw]
    return {"chunks": chunks, "tokenizerMode": chunking.tokenizer_mode()}


@app.post("/internal/kb/build")
def kb_build(req: KbBuildRequest):
    """构建知识库版本索引（Chroma + BM25），chunk 文本由 Java 传入。"""
    try:
        return builder.build_kb_index(req.versionLabel, req.chunks)
    except Exception:
        # 不把异常原文回传客户端（可能含内部路径/依赖细节），详情只进服务端日志。
        logger.exception("知识库索引构建失败：label=%s", req.versionLabel)
        raise _fail(500, "INTERNAL_ERROR", "索引构建失败")


@app.post("/internal/kb/validate")
def kb_validate(req: KbValidateRequest):
    """抽样自检索对账（阶段③ T3.3）。"""
    try:
        return builder.validate_kb_index(req.versionLabel, req.sampleChunks)
    except Exception:
        logger.exception("知识库索引验证失败：label=%s", req.versionLabel)
        raise _fail(500, "INTERNAL_ERROR", "索引验证失败")


@app.post("/internal/contract/build")
def contract_build(req: ContractBuildRequest):
    """构建合同版本索引（阶段④ T4.4：供历史合同检索 search_contract_history）。"""
    try:
        return builder.build_contract_index(req.versionId, req.blocks)
    except Exception:
        logger.exception("合同索引构建失败：versionId=%s", req.versionId)
        raise _fail(500, "INTERNAL_ERROR", "合同索引构建失败")


@app.post("/internal/retrieve")
def retrieve(req: RetrieveRequest):
    """检索端点（F2 / 阶段③ T3.4）：按 scope 解析集合 → 向量+BM25 融合 → 版本化缓存。"""
    if req.scope == "kb":
        if not req.kbVersionLabel:
            raise _fail(400, "VALIDATION_ERROR", "kb 检索必须提供 kbVersionLabel")
        collections = [kb_collection(req.kbVersionLabel)]
    elif req.scope == "contract":
        collections = [contract_collection(vid) for vid in req.contractVersionIds]
    else:
        raise _fail(400, "VALIDATION_ERROR", "scope 仅支持 kb / contract")
    try:
        retriever = _get_retriever()
        hits = retriever.retrieve(req.query, collections, scope=req.scope,
                                  kb_version_id=req.kbVersionLabel,
                                  contract_version_ids=req.contractVersionIds,
                                  top_k=req.topK)
        degraded = retriever.degraded
    except Exception:
        logger.exception("检索失败：scope=%s", req.scope)
        raise _fail(500, "INTERNAL_ERROR", "检索失败")
    return {"hits": hits, "degraded": degraded}


@app.post("/internal/read-reference")
def read_reference(req: ReadReferenceRequest):
    """补读完整条文/相邻段落（阶段③ T3.4）：经 Java 网关读 MySQL 权威文本。"""
    try:
        return gateway.post("/internal/gateway/knowledge/reference",
                            {"referenceId": req.referenceId, "scope": req.scope})
    except GatewayError as exc:
        # 业务错误（NOT_FOUND / VALIDATION_ERROR）透传原码；仅网关不可达映射 502。
        raise _gateway_fail(exc)
    except Exception:
        logger.exception("补读参考文本失败：referenceId=%s", req.referenceId)
        raise _fail(502, "GATEWAY_UNREACHABLE", "补读失败")


@app.post("/internal/validate-review")
def validate(req: ValidateRequest):
    try:
        doc = Document.model_validate(req.document)
        review = validate_review(req.review, doc, set(req.seen))
    except (ValidationError, ValueError) as exc:
        raise _fail(400, "VALIDATION_ERROR", str(exc))
    return review.model_dump()


class ValidateAnswerRequest(BaseModel):
    answer: dict


@app.post("/internal/validate-answer")
def validate_answer_endpoint(req: ValidateAnswerRequest):
    """问答结果结构快校验（业务状态 vs 必填字段）；引用定位由 Java 落库复验完成。"""
    try:
        answer = validate_answer(req.answer)
    except (ValidationError, ValueError) as exc:
        raise _fail(400, "VALIDATION_ERROR", str(exc))
    return answer.model_dump()


@app.post("/internal/agent/start")
def agent_start(req: AgentStartRequest):
    """启动审查运行（同步阻塞至 INTERRUPTED/COMPLETED/FAILED，thread_id=runId 幂等）。"""
    try:
        return agent.start(gateway, req.runId)
    except GatewayError as exc:
        raise _gateway_fail(exc)


@app.post("/internal/agent/resume")
def agent_resume(req: AgentResumeRequest):
    """人工确认后恢复（Command(resume=accepted) 排空 interrupt）。"""
    try:
        return agent.resume(gateway, req.runId, req.accepted)
    except GatewayError as exc:
        raise _gateway_fail(exc)


@app.get("/internal/agent/status")
def agent_status(run_id: str):
    """查询运行状态（经 Java 网关确认运行存在）。"""
    try:
        return agent.status(gateway, run_id)
    except GatewayError as exc:
        raise _gateway_fail(exc)
