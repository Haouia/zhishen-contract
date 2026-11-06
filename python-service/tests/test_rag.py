"""RAG 管线单元测试（阶段③ T3.1/T3.3/T3.4）：切分 / BM25 / 融合 / 知识解析 / 索引构建验证 / 检索。"""
import pytest

from contract_service.api import main as api_main
from contract_service.documents import parse_knowledge_text
from contract_service.rag import builder
from contract_service.rag.bm25 import BM25
from contract_service.rag.builder import build_kb_index, get_chroma, get_embedder, validate_kb_index
from contract_service.rag.chroma_store import kb_collection
from contract_service.rag.chunking import chunk_long, chunk_paragraphs, chunk_regulation
from contract_service.rag.fusion import rrf_fuse
from contract_service.rag.retriever import Retriever


@pytest.fixture(autouse=True)
def reset_rag_singletons():
    """每个用例重置模块级单例，避免索引/嵌入器状态跨用例泄漏。"""
    builder._embedder = None
    builder._chroma = None
    api_main._retriever = None
    yield
    builder._embedder = None
    builder._chroma = None
    api_main._retriever = None


def test_chunk_regulation按条文切分并提取条文号():
    content = "第一章 总则\n第一条 为了规范……\n第二条 本法所称……\n第三条 施行……"
    chunks = chunk_regulation(content)
    assert chunks[0].chunk_type == "SECTION"
    assert chunks[1].chunk_type == "ARTICLE"
    assert chunks[1].article_no == "第一条"
    assert any(c.article_no == "第三条" for c in chunks)


def test_chunk_paragraphs按空行切分():
    content = "第一段内容。\n\n第二段内容。\n\n第三段内容。"
    chunks = chunk_paragraphs(content)
    assert len(chunks) == 3
    assert chunks[0].text == "第一段内容。"


def test_chunk_long长文本滑窗切分():
    text = "字" * 100
    chunks = chunk_long(text, max_tokens=30, overlap_tokens=10)
    assert len(chunks) > 1
    # 每个窗口不超过 max_tokens
    assert all(len(c.text) <= 30 for c in chunks)


def test_bm25关键词检索命中():
    bm = BM25()
    bm.index([("d1", "付款条件三十日内支付"),
              ("d2", "知识产权归甲方所有"),
              ("d3", "付款期限与违约付款责任")])
    ranked = bm.search("付款")
    assert ranked
    assert ranked[0][0] in ("d1", "d3")


def test_rrf_fuse融合多路召回():
    result = rrf_fuse([["a", "b", "c"], ["b", "a", "d"]], top_n=3)
    ids = [doc_id for doc_id, _ in result]
    assert "a" in ids and "b" in ids
    assert ids[0] in ("a", "b")


def test_parse_knowledge_text法规切分并计算摘要():
    doc = parse_knowledge_text("示例条例", "第一条 内容甲。\n第二条 内容乙。", "LAW")
    assert doc.title == "示例条例"
    assert len(doc.content_sha256) == 64
    assert any(c.chunk_type == "ARTICLE" for c in doc.chunks)


def test_build_and_validate索引自检索对账(tmp_path):
    chunks = [
        {"docId": "c0001", "text": "第一条 付款条件三十日内支付",
         "sourceType": "LAW", "sourceId": "s1", "chunkId": "c0001",
         "articleNo": "第一条", "charStart": 0, "charEnd": 12},
        {"docId": "c0002", "text": "第二条 知识产权归甲方所有",
         "sourceType": "LAW", "sourceId": "s1", "chunkId": "c0002",
         "articleNo": "第二条", "charStart": 12, "charEnd": 24},
        {"docId": "c0003", "text": "第三条 交付期限为签约后十日",
         "sourceType": "LAW", "sourceId": "s1", "chunkId": "c0003",
         "articleNo": "第三条", "charStart": 24, "charEnd": 36},
    ]
    built = build_kb_index("test-v1", chunks, bm25_dir=str(tmp_path))
    assert built["chunkCount"] == 3
    assert built["collection"].startswith("kb-test-v1")

    samples = [{"docId": c["docId"], "text": c["text"]} for c in chunks]
    result = validate_kb_index("test-v1", samples, bm25_dir=str(tmp_path))
    assert result["validationStatus"] == "PASSED"
    assert result["details"]["matched"] == 3


def test_retrieve融合检索命中知识库(tmp_path):
    chunks = [
        {"docId": "c0001", "text": "付款条件三十日内支付",
         "sourceType": "LAW", "sourceId": "s1", "chunkId": "c0001",
         "articleNo": "第一条", "charStart": 0, "charEnd": 10},
        {"docId": "c0002", "text": "知识产权归甲方所有",
         "sourceType": "LAW", "sourceId": "s1", "chunkId": "c0002",
         "articleNo": "第二条", "charStart": 10, "charEnd": 20},
        {"docId": "c0003", "text": "交付期限为签约后十日",
         "sourceType": "LAW", "sourceId": "s1", "chunkId": "c0003",
         "articleNo": "第三条", "charStart": 20, "charEnd": 30},
    ]
    build_kb_index("retr-v1", chunks, bm25_dir=str(tmp_path))
    retriever = Retriever(embedder=get_embedder(), chroma=get_chroma(), bm25_dir=str(tmp_path))
    hits = retriever.retrieve("付款", [kb_collection("retr-v1")], scope="kb",
                              kb_version_id="retr-v1", contract_version_ids=[], top_k=5)
    assert hits
    assert hits[0]["docId"] == "c0001"
