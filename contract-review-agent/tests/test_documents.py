"""documents.parse_document / export_docx 的单元测试（T1.3）。

覆盖：三种格式、10MiB / 30 页 / 20000 字符边界、zip 炸弹、
加密 / 扫描 / 修订拒绝、无文本页、块 ID 稳定性。
"""

import pytest

from contract_agent.documents import export_docx, parse_document


# ---------------------------------------------------------------------------
# 三种格式
# ---------------------------------------------------------------------------


def test_parse_text_format():
    doc = parse_document("a.txt", "第一行\n第二行\n".encode("utf-8"))
    assert doc.format == "text"
    assert len(doc.blocks) == 2
    assert doc.blocks[0].text == "第一行"


def test_parse_docx_format(make_docx):
    data = make_docx(["段落一", "段落二"])
    doc = parse_document("a.docx", data)
    assert doc.format == "docx"
    assert [b.text for b in doc.blocks] == ["段落一", "段落二"]


def test_parse_pdf_format(make_pdf):
    data = make_pdf(["第一页内容", "第二页内容"])
    doc = parse_document("a.pdf", data)
    assert doc.format == "pdf"
    assert doc.blocks[0].page == 1
    assert any(b.page == 2 for b in doc.blocks)


# ---------------------------------------------------------------------------
# 边界
# ---------------------------------------------------------------------------


def test_empty_data_rejected():
    with pytest.raises(ValueError, match="文件为空"):
        parse_document("a.txt", b"")


def test_over_10mib_rejected():
    with pytest.raises(ValueError, match="10 MiB"):
        parse_document("a.txt", b"x" * (10 * 1024 * 1024 + 1))


def test_pdf_30_pages_ok(make_pdf):
    doc = parse_document("a.pdf", make_pdf(["第" + str(i) for i in range(1, 31)]))
    assert doc.blocks[0].page == 1


def test_pdf_31_pages_rejected(make_pdf):
    with pytest.raises(ValueError, match="1–30 页"):
        parse_document("a.pdf", make_pdf(["第" + str(i) for i in range(1, 32)]))


def test_text_over_20000_chars_rejected():
    # 两个段落各 10001 字符：全文 20002 > 20000，但每段 < 20000（避开单段上限）
    data = ("字" * 10001 + "\n" + "字" * 10001).encode("utf-8")
    with pytest.raises(ValueError, match="20,000 字符"):
        parse_document("a.txt", data)


def test_unsupported_format_rejected():
    with pytest.raises(ValueError, match="只支持 DOCX"):
        parse_document("a.xlsx", b"data")


# ---------------------------------------------------------------------------
# 恶意 / 拒绝样本
# ---------------------------------------------------------------------------


def test_zip_bomb_rejected(make_zip_bomb_docx):
    with pytest.raises(ValueError, match="压缩率异常"):
        parse_document("a.docx", make_zip_bomb_docx())


def test_encrypted_pdf_rejected(make_encrypted_pdf):
    with pytest.raises(ValueError, match="加密 PDF"):
        parse_document("a.pdf", make_encrypted_pdf())


def test_scanned_pdf_rejected(make_blank_pdf):
    with pytest.raises(ValueError, match="无可提取文字"):
        parse_document("a.pdf", make_blank_pdf())


def test_revision_docx_rejected(make_revision_docx):
    with pytest.raises(ValueError, match="未处理修订"):
        parse_document("a.docx", make_revision_docx())


# ---------------------------------------------------------------------------
# 块 ID 稳定性
# ---------------------------------------------------------------------------


def test_block_id_stability():
    doc = parse_document("a.txt", "甲\n乙\n丙\n".encode("utf-8"))
    assert [b.id for b in doc.blocks] == ["p0001", "p0002", "p0003"]
    # 相同输入产生相同 sha256
    doc2 = parse_document("a.txt", "甲\n乙\n丙\n".encode("utf-8"))
    assert doc.sha256 == doc2.sha256


def test_whitespace_only_lines_skipped():
    doc = parse_document("a.txt", "甲\n   \n乙\n".encode("utf-8"))
    assert [b.text for b in doc.blocks] == ["甲", "乙"]


# ---------------------------------------------------------------------------
# 导出
# ---------------------------------------------------------------------------


def test_export_docx_roundtrip():
    data = export_docx("第一段\n第二段")
    assert data[:2] == b"PK"  # zip 魔数
    doc = parse_document("out.docx", data)
    assert [b.text for b in doc.blocks] == ["第一段", "第二段"]


def test_export_docx_empty_rejected():
    with pytest.raises(ValueError, match="导出正文为空"):
        export_docx("")
