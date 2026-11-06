"""pytest 共享 fixture：文档格式样本生成器与基准合同文档。

注意：可复用的构造函数放在 tests/_helpers.py（供测试模块直接 import），
本文件只保留 fixture，避免 conftest 被 pytest 自动加载与手动 import 重复执行。
"""

import io
import zipfile

import pytest

from tests._helpers import SAMPLE_TEXTS, make_doc


@pytest.fixture
def sample_doc():
    return make_doc(SAMPLE_TEXTS)


@pytest.fixture
def make_docx():
    """返回函数：传入段落文本列表，生成 DOCX 字节。"""

    def _make(paragraphs: list[str]) -> bytes:
        from docx import Document as Word

        doc = Word()
        for p in paragraphs:
            doc.add_paragraph(p)
        buf = io.BytesIO()
        doc.save(buf)
        return buf.getvalue()

    return _make


@pytest.fixture
def make_pdf():
    """返回函数：传入每页文本，生成 PDF 字节。"""

    def _make(pages: list[str]) -> bytes:
        from reportlab.pdfgen import canvas

        buf = io.BytesIO()
        c = canvas.Canvas(buf)
        for text in pages:
            c.drawString(72, 720, text)
            c.showPage()
        c.save()
        return buf.getvalue()

    return _make


@pytest.fixture
def make_encrypted_pdf():
    """生成一个加密 PDF。"""

    def _make(text: str = "保密内容") -> bytes:
        from reportlab.lib.pdfencrypt import StandardEncryption
        from reportlab.pdfgen import canvas

        buf = io.BytesIO()
        c = canvas.Canvas(buf, encrypt=StandardEncryption("user", "owner"))
        c.drawString(72, 720, text)
        c.showPage()
        c.save()
        return buf.getvalue()

    return _make


@pytest.fixture
def make_blank_pdf():
    """生成一个无可提取文字的 PDF（模拟扫描件/空白页）。"""

    def _make(pages: int = 1) -> bytes:
        from reportlab.pdfgen import canvas

        buf = io.BytesIO()
        c = canvas.Canvas(buf)
        for _ in range(pages):
            c.showPage()
        c.save()
        return buf.getvalue()

    return _make


@pytest.fixture
def make_revision_docx():
    """构造一个含 <w:ins> 修订标记的最小 DOCX（触发修订拒绝）。"""

    def _make() -> bytes:
        w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        document_xml = (
            f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
            f'<w:document xmlns:w="{w}"><w:body><w:p>'
            f'<w:ins w:id="1" w:author="a"><w:r><w:t>新增</w:t></w:r></w:ins>'
            f"</w:p></w:body></w:document>"
        )
        content_types = (
            '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
            '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
            '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
            '<Default Extension="xml" ContentType="application/xml"/>'
            '<Override PartName="/word/document.xml" '
            'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
            "</Types>"
        )
        rels = (
            '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
            '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            '<Relationship Id="rId1" '
            'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" '
            'Target="word/document.xml"/></Relationships>'
        )
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("[Content_Types].xml", content_types)
            z.writestr("_rels/.rels", rels)
            z.writestr("word/document.xml", document_xml)
        return buf.getvalue()

    return _make


@pytest.fixture
def make_zip_bomb_docx():
    """构造一个压缩率异常的 DOCX（zip 炸弹防护样本）。"""

    def _make() -> bytes:
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
            # 高度可压缩内容：file_size 大、compress_size 小，压缩比远超 200
            z.writestr("word/document.xml", "A" * 1_000_000)
        return buf.getvalue()

    return _make
