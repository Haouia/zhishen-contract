"""文档解析/导出边界测试（审计 C4）。

覆盖：txt/docx/pdf 正常解析、大小与字符上限、DOCX XML 声明/压缩炸弹/修订拒绝、
加密 PDF/扫描件/页数限制、导出回读、知识文本解析。全部在内存构造，无外部依赖。
"""

import io
import zipfile

import pytest
from pypdf import PdfWriter

from contract_service.documents import (
    MAX_FILE,
    ParseError,
    export_docx,
    parse_document,
    parse_knowledge_text,
)


def _zip(entries: dict[str, bytes]) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in entries.items():
            z.writestr(name, data)
    return buf.getvalue()


def _pdf(pages: int = 1, encrypt: str | None = None) -> bytes:
    writer = PdfWriter()
    for _ in range(pages):
        writer.add_blank_page(width=200, height=200)
    if encrypt:
        writer.encrypt(encrypt)
    buf = io.BytesIO()
    writer.write(buf)
    return buf.getvalue()


def _document_xml(body: str) -> bytes:
    return (
        '<?xml version="1.0" encoding="UTF-8"?>'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        f"<w:body>{body}</w:body></w:document>"
    ).encode("utf-8")


def _assert_code(exc: pytest.ExceptionInfo, code: str):
    assert isinstance(exc.value, ParseError)
    assert exc.value.code == code


def test_txt按行切块并保留来源定位():
    data = "甲方：星辰科技\n乙方：云图软件".encode("utf-8")
    doc = parse_document("合同.txt", data)

    assert doc.format == "text"
    assert [b.text for b in doc.blocks] == ["甲方：星辰科技", "乙方：云图软件"]
    assert doc.blocks[0].source == "文本第 1 行"
    assert doc.sha256


def test_普通模式折叠空白而严格模式保留():
    data = "甲   方：A\n\n乙方：B".encode("utf-8")

    normal = parse_document("a.txt", data)
    strict = parse_document("a.txt", data, normalize="strict")

    assert normal.blocks[0].text == "甲 方：A"
    assert strict.blocks[0].text == "甲   方：A"
    assert len(strict.blocks) == 2, "空段不入块（Block.text 至少 1 字符）"


def test_空文件与超大文件拒绝():
    for data in (b"", b"x" * (MAX_FILE + 1)):
        with pytest.raises(ParseError) as exc:
            parse_document("a.txt", data)
        _assert_code(exc, "FILE_TOO_LARGE")


def test_正文超过两万字符拒绝():
    with pytest.raises(ParseError) as exc:
        parse_document("a.txt", ("字" * 20_001).encode("utf-8"))
    _assert_code(exc, "TEXT_LIMIT")


def test_不支持的扩展名拒绝():
    with pytest.raises(ParseError) as exc:
        parse_document("a.md", "正文".encode("utf-8"))
    _assert_code(exc, "PARSE_ERROR")


def test_docx含DOCTYPE或ENTITY拒绝():
    for marker in (b"<!DOCTYPE", b"<!ENTITY"):
        data = _zip({"word/document.xml": marker + b" <x/>"})
        with pytest.raises(ParseError):
            parse_document("a.docx", data)


def test_docx压缩率异常拒绝():
    bomb = b"\x00" * (2 * 1024 * 1024)
    with pytest.raises(ParseError) as exc:
        parse_document("bomb.docx", _zip({"word/document.xml": bomb}))
    assert "压缩率" in str(exc.value)


def test_docx含修订标记拒绝并给出稳定错误码():
    data = _zip({"word/document.xml": _document_xml("<w:p><w:ins/></w:p>")})
    with pytest.raises(ParseError) as exc:
        parse_document("a.docx", data)
    _assert_code(exc, "UNSUPPORTED_REVISIONS")


def test_扫描件PDF拒绝():
    with pytest.raises(ParseError) as exc:
        parse_document("scan.pdf", _pdf(1))
    _assert_code(exc, "SCANNED")


def test_加密PDF拒绝():
    with pytest.raises(ParseError) as exc:
        parse_document("locked.pdf", _pdf(1, encrypt="pw"))
    _assert_code(exc, "ENCRYPTED")


def test_PDF页数超限拒绝():
    with pytest.raises(ParseError) as exc:
        parse_document("long.pdf", _pdf(31))
    _assert_code(exc, "PAGE_LIMIT")


def test_导出DOCX可回读且逐字一致():
    text = "第一段：甲方应于验收后付款。\n第二段：乙方应在十日内交付。"
    data = export_docx(text)

    doc = parse_document("导出.docx", data)

    assert [b.text for b in doc.blocks] == text.splitlines()


def test_导出空内容或超长拒绝():
    for text in ("", "字" * 40_001):
        with pytest.raises(ParseError) as exc:
            export_docx(text)
        _assert_code(exc, "TEXT_LIMIT")


def test_知识文本按来源类型切分():
    doc = parse_knowledge_text(
        "示例指引", "第一条 应当付款。\n第二条 应当交付。", source_type="LAW")

    assert doc.title == "示例指引"
    assert doc.content_sha256
    assert [c.chunk_type for c in doc.chunks] == ["ARTICLE", "ARTICLE"]
    assert [c.article_no for c in doc.chunks] == ["第一条", "第二条"]
    assert doc.tokenizer_mode in {"bge", "char_approx"}


def test_知识文本空标题或超长拒绝():
    with pytest.raises(ParseError) as exc:
        parse_knowledge_text(" ", "正文")
    _assert_code(exc, "VALIDATION_ERROR")

    with pytest.raises(ParseError) as exc:
        parse_knowledge_text("标题", "字" * 500_001)
    _assert_code(exc, "TEXT_LIMIT")
