"""RAG 管线单元测试（阶段③ T3.1/T3.3/T3.4）：切分 / BM25 / 融合 / 知识解析 / 索引构建验证 / 检索。"""
import pytest

from contract_service.api import main as api_main
from contract_service.documents import parse_knowledge_text
from contract_service.rag import builder
import contract_service.rag.chunking as chunking_mod
from contract_service.rag.bm25 import BM25
from contract_service.rag.builder import build_kb_index, get_chroma, get_embedder, validate_kb_index
from contract_service.rag.chroma_store import kb_collection
from contract_service.rag.embedding import Embedder, FALLBACK_MODEL_VERSION, MODEL_NAME, MODEL_VERSION
from contract_service.rag.chunking import (
    MAX_TOKENS,
    OVERLAP_TOKENS,
    _default_tokenize,
    chunk_long,
    chunk_paragraphs,
    chunk_regulation,
    split_handbook,
    tokenizer_mode,
)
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


# ── M2-1：384/64 长段切分边界（显式注入字符 tokenizer，保证无 bge 依赖也可复现） ──

def test_chunk_long_383_384_385_token边界():
    # 383 / 384 token 不超过阈值 → 单块
    assert len(chunk_long("字" * 383, max_tokens=MAX_TOKENS,
                          overlap_tokens=OVERLAP_TOKENS, tokenize=_default_tokenize)) == 1
    assert len(chunk_long("字" * 384, max_tokens=MAX_TOKENS,
                          overlap_tokens=OVERLAP_TOKENS, tokenize=_default_tokenize)) == 1
    # 385 token 超过阈值 → 两块，首块恰好 384，次块 65（= 385 - (384 - 64)）
    chunks = chunk_long("字" * 385, max_tokens=MAX_TOKENS,
                        overlap_tokens=OVERLAP_TOKENS, tokenize=_default_tokenize)
    assert len(chunks) == 2
    assert len(chunks[0].text) == 384
    assert len(chunks[1].text) == 65
    assert chunks[0].chunk_id == "p"
    assert chunks[1].chunk_id == "p-2"


def test_chunk_long重叠区可回溯():
    text = "字" * 385
    chunks = chunk_long(text, max_tokens=384, overlap_tokens=64, tokenize=_default_tokenize)
    assert len(chunks) == 2
    # 相邻块重叠 64 token：次块开头 == 首块末尾 64 token
    assert chunks[1].text[:64] == chunks[0].text[-64:]
    # 字符偏移连续且可回溯到原文（首块 [0,384)，次块从 320 起）
    assert chunks[0].char_start == 0 and chunks[0].char_end == 384
    assert chunks[1].char_start == 320 and chunks[1].char_end == 385
    assert chunks[1].text == text[chunks[1].char_start:chunks[1].char_end]


def test_chunk_long空段返回空列表():
    assert chunk_long("", tokenize=_default_tokenize) == []


def _force_char_tokenizer(monkeypatch):
    """强制字符近似 tokenizer（无 bge 依赖时确定性复现 384/64 边界）。"""
    monkeypatch.setattr(chunking_mod, "_bge_tokenizer", None)
    monkeypatch.setattr(chunking_mod, "_bge_attempted", True)


def test_chunk_regulation长条文切分保持条文号与偏移(monkeypatch):
    _force_char_tokenizer(monkeypatch)
    long_article = "第一条 " + "字" * 400
    content = long_article + "\n第二条 内容乙。"
    chunks = chunk_regulation(content)

    first = [c for c in chunks if c.article_no == "第一条"]
    assert len(first) > 1, "超长条文应切成多块"
    # 条文号与块类型贯穿子块，块 ID 稳定（c0001、c0001-2 …）
    assert all(c.chunk_type == "ARTICLE" for c in first)
    assert first[0].chunk_id == "c0001"
    assert first[1].chunk_id == "c0001-2"
    # 字符偏移单调递增且不越界，首块起始即条文号在原文中的位置
    offsets = [c.char_start for c in first]
    assert offsets == sorted(offsets)
    assert first[0].char_start == content.index("第一条")
    # 条文号前的 SECTION 与后续第二条不受影响
    assert any(c.article_no == "第二条" and c.chunk_id == "c0002" for c in chunks)


def test_chunk_paragraphs长段落切分保持偏移(monkeypatch):
    _force_char_tokenizer(monkeypatch)
    long_para = "段" * 500
    content = long_para + "\n\n短段。"
    chunks = chunk_paragraphs(content)
    long_chunks = [c for c in chunks if c.chunk_type == "PARAGRAPH" and len(c.text) > 1]
    assert len(long_chunks) > 1
    assert all(c.char_end > c.char_start for c in chunks)
    # 首块锚定原文起点，次块与首块重叠 64 字符
    assert long_chunks[0].char_start == 0
    assert long_chunks[1].char_start == MAX_TOKENS - OVERLAP_TOKENS


def test_split_handbook长条目切分(monkeypatch):
    _force_char_tokenizer(monkeypatch)
    long_item = "条" * 400
    content = long_item + "\n短条目。"
    chunks = split_handbook(content)
    long_chunks = [c for c in chunks if c.chunk_type == "HANDBOOK_ITEM" and len(c.text) > 1]
    assert len(long_chunks) > 1
    assert all(c.chunk_id.startswith("h") for c in chunks)


def test_tokenizer_mode返回合法取值():
    assert tokenizer_mode() in ("bge", "char_approx")


# ── M2-2：真实嵌入与版本记录（降级必须明确标识，不冒充 bge） ──

def test_embedder_model_version反映降级状态():
    embedder = Embedder()
    assert embedder.model_name == MODEL_NAME
    embedder._degraded = False
    assert embedder.model_version == MODEL_VERSION
    # 降级时返回 fallback 标识，绝不继续伪装 bge 版本
    embedder._degraded = True
    assert embedder.model_version == FALLBACK_MODEL_VERSION


def test_build_kb_index返回实际加载模型与降级标识(tmp_path, monkeypatch):
    class FakeEmbedder:
        model_name = MODEL_NAME
        degraded = True

        @property
        def model_version(self):
            return FALLBACK_MODEL_VERSION

        def embed(self, texts):
            return [[0.0] * 4 for _ in texts]

    monkeypatch.setattr(builder, "_embedder", FakeEmbedder())
    chunks = [{"docId": "c0001", "text": "第一条 内容甲", "sourceType": "LAW",
               "sourceId": "s1", "chunkId": "c0001", "articleNo": "第一条",
               "charStart": 0, "charEnd": 6}]
    built = build_kb_index("m2-v1", chunks, bm25_dir=str(tmp_path))
    assert built["modelName"] == MODEL_NAME
    assert built["modelVersion"] == FALLBACK_MODEL_VERSION
    assert built["degraded"] is True


def test_bm25关键词检索命中():
    bm = BM25()
    bm.index([("d1", "付款条件三十日内支付"),
              ("d2", "知识产权归甲方所有"),
              ("d3", "付款期限与违约付款责任")])
    ranked = bm.search("付款")
    assert ranked
    assert ranked[0][0] in ("d1", "d3")


def test_bm25保存失败保留上一次索引(tmp_path, monkeypatch):
    target = tmp_path / "index.json"
    bm = BM25()
    bm.index([("old", "验收指标")])
    bm.save(target)
    bm.index([("new", "付款期限")])

    def fail_replace(_source, _target):
        raise OSError("模拟索引替换失败")

    monkeypatch.setattr(type(target), "replace", fail_replace)
    with pytest.raises(OSError, match="替换失败"):
        bm.save(target)
    assert BM25.load(target).search("验收")[0][0] == "old"
    assert list(tmp_path.iterdir()) == [target]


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
