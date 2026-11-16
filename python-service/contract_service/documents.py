import io
import re
import unicodedata
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

from docx import Document as Word
from docx.table import Table
from pypdf import PdfReader

from .schema import Block, Document, KnowledgeChunk, KnowledgeDocument, digest

MAX_FILE = 10 * 1024 * 1024
# DOCX/PDF 解压与解析防护阈值（集中为模块常量，便于审计与调整）
DOCX_MAX_ENTRIES = 1000
DOCX_MAX_UNCOMPRESSED = 40 * 1024 * 1024
DOCX_MAX_COMPRESSION_RATIO = 200
PDF_MAX_PAGES = 30
PDF_MAX_PAGE_STREAM = 8 * 1024 * 1024
MAX_CONTRACT_CHARS = 20_000
MAX_BLOCKS = 1000
MAX_EXPORT_CHARS = 40_000
W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"


class ParseError(ValueError):
    """解析边界错误：携带契约稳定错误码，替代按中文消息字符串反查错误码。"""

    def __init__(self, message: str, code: str = "PARSE_ERROR"):
        super().__init__(message)
        self.code = code


def parse_document(name: str, data: bytes, normalize: str = "normal") -> Document:
    if not data or len(data) > MAX_FILE:
        raise ParseError("文件为空或超过 10 MiB", "FILE_TOO_LARGE")
    kind = Path(name).suffix.lower().lstrip(".")
    rows, warnings = [], []
    try:
        if kind == "txt":
            kind = "text"
            rows = [(t, f"文本第 {i} 行", None) for i, t in enumerate(data.decode("utf-8-sig").splitlines(), 1)]
        elif kind == "docx":
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                infos = z.infolist()
                if (len(infos) > DOCX_MAX_ENTRIES
                        or sum(i.file_size for i in infos) > DOCX_MAX_UNCOMPRESSED):
                    raise ParseError("DOCX 解压体积或条目数超限")
                if any(i.file_size / max(i.compress_size, 1) > DOCX_MAX_COMPRESSION_RATIO
                       for i in infos):
                    raise ParseError("DOCX 压缩率异常")
                for info in infos:
                    if info.filename.startswith("word/") and info.filename.endswith(".xml"):
                        raw = z.read(info)
                        if b"<!DOCTYPE" in raw or b"<!ENTITY" in raw:
                            raise ParseError("DOCX 含不支持的 XML 声明")
                        root = ET.fromstring(raw)
                        if any(e.tag in {W + t for t in ("ins", "del", "moveFrom", "moveTo")} for e in root.iter()):
                            raise ParseError("DOCX 含未处理修订，请先接受或拒绝修订",
                                             "UNSUPPORTED_REVISIONS")
            doc = Word(io.BytesIO(data))
            for i, item in enumerate(doc.iter_inner_content(), 1):
                if isinstance(item, Table):
                    for j, row in enumerate(item.rows, 1):
                        cells = list(dict.fromkeys(c._tc for c in row.cells))
                        text = " | ".join("".join(e.text or "" for e in c.iter(W + "t")) for c in cells)
                        rows.append((text, f"表格块 {i} 第 {j} 行", None))
                else:
                    rows.append((item.text, f"正文段落 {i}", None))
            warnings.append("仅提取正文与普通表格；图片、页眉页脚、文本框及复杂版式请对照原件核对。")
        elif kind == "pdf":
            reader = PdfReader(io.BytesIO(data))
            if reader.is_encrypted:
                raise ParseError("不支持加密 PDF", "ENCRYPTED")
            if not 1 <= len(reader.pages) <= PDF_MAX_PAGES:
                raise ParseError(f"PDF 必须为 1–{PDF_MAX_PAGES} 页", "PAGE_LIMIT")
            for i, page in enumerate(reader.pages, 1):
                content = page.get_contents()
                if content is not None:
                    # 先按声明长度（/Length，未解压大小）拦截超大内容流，避免 get_data() 整段解压的内存峰值
                    try:
                        declared = content.get("/Length")
                        declared = int(declared) if declared is not None else None
                    except (AttributeError, TypeError, ValueError):
                        declared = None
                    if declared is not None and declared > PDF_MAX_PAGE_STREAM:
                        raise ParseError("PDF 页面内容流超限")
                    if len(content.get_data()) > PDF_MAX_PAGE_STREAM:
                        raise ParseError("PDF 页面内容流超限")
                text = page.extract_text() or ""
                if not text.strip():
                    raise ParseError(f"PDF 第 {i} 页无可提取文字；不支持扫描件或混合扫描页",
                                     "SCANNED")
                rows.extend((t, f"PDF 第 {i} 页第 {j} 文本块", i) for j, t in enumerate(text.splitlines(), 1))
            warnings.append("PDF 阅读顺序、断行及表格可能不准确；请确认提取结果。")
        else:
            raise ParseError("只支持 DOCX、文字 PDF 和 UTF-8 文本")
    except ParseError:
        raise
    except Exception as exc:
        raise ParseError("无法解析文件，请检查格式或改用粘贴文本") from exc
    blocks = []
    strict = normalize == "strict"
    for text, source, page in rows:
        if strict:
            # 严格规范化：仅 NFC + CRLF→LF，不折叠空白（导出回读比对专用）。
            text = unicodedata.normalize("NFC", text.replace("\r\n", "\n").replace("\r", "\n"))
        else:
            text = re.sub(r"\s+", " ", text).strip()
        # 空段不入块（Block.text 至少 1 字符）；单块超合同上限直接按 TEXT_LIMIT 拒绝，
        # 避免 pydantic 校验异常绕过契约错误码。
        if not text:
            continue
        if len(text) > MAX_CONTRACT_CHARS:
            raise ParseError("提取正文为空或超过 20,000 字符 / 1,000 段", "TEXT_LIMIT")
        blocks.append(Block(id=f"p{len(blocks)+1:04d}", text=text, source=source, page=page))
    text = "\n".join(b.text for b in blocks)
    if not text or len(text) > MAX_CONTRACT_CHARS or len(blocks) > MAX_BLOCKS:
        raise ParseError("提取正文为空或超过 20,000 字符 / 1,000 段", "TEXT_LIMIT")
    if any(ord(c) < 32 and c != "\n" for c in text):
        raise ParseError("正文含非法控制字符")
    return Document(name=Path(name).name, format=kind, blocks=blocks, sha256=digest(text), warnings=warnings)


def export_docx(text: str) -> bytes:
    if not text or len(text) > MAX_EXPORT_CHARS:
        raise ParseError("导出正文为空或过长", "TEXT_LIMIT")
    doc = Word()
    from docx.shared import Pt
    style = doc.styles["Normal"]
    style.font.name, style.font.size = "Microsoft YaHei", Pt(11)
    style.element.rPr.rFonts.set(W + "eastAsia", "微软雅黑")
    for line in text.splitlines():
        doc.add_paragraph(line)
    output = io.BytesIO()
    doc.save(output)
    return output.getvalue()


# 知识资料独立上限（不套用合同 20,000 字符）
MAX_KNOWLEDGE_CHARS = 500_000


def parse_knowledge_text(title: str, content: str, source_type: str = "OTHER") -> KnowledgeDocument:
    """知识资料解析与切分草案（阶段③ T3.1）。

    按来源类型选择切分：法规/司法解释按条文，商业手册按条目，其余按段落。
    返回 content + content_sha256 + chunks 草案；chunk 落库由 Java 侧完成。
    """
    if not title or not title.strip():
        raise ParseError("资料标题不能为空", "VALIDATION_ERROR")
    if not content or not content.strip():
        raise ParseError("资料内容不能为空", "VALIDATION_ERROR")
    if len(content) > MAX_KNOWLEDGE_CHARS:
        raise ParseError("资料内容超过 500,000 字符上限", "TEXT_LIMIT")

    from .rag import chunking
    if source_type in ("LAW", "ADMINISTRATIVE_REGULATION", "JUDICIAL_INTERPRETATION"):
        raw = chunking.chunk_regulation(content)
    elif source_type == "COMMERCIAL_HANDBOOK":
        raw = chunking.split_handbook(content)
    else:
        raw = chunking.chunk_paragraphs(content, "SECTION")

    chunks = [
        KnowledgeChunk(chunk_id=c.chunk_id, text=c.text, char_start=c.char_start,
                       char_end=c.char_end, chunk_type=c.chunk_type, article_no=c.article_no,
                       token_count=c.token_count)
        for c in raw
    ]
    return KnowledgeDocument(title=title, content=content, content_sha256=digest(content),
                             chunks=chunks, tokenizer_mode=chunking.tokenizer_mode())
