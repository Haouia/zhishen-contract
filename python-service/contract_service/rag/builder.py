"""知识库索引构建与验证（阶段③ T3.3）。

构建：成员 chunk → Chroma 集合 + BM25 落盘；验证：抽样 chunk 自检索对账。
Python 只写派生索引（Chroma/BM25），不直连 MySQL；chunk 文本由 Java 传入。
"""
from __future__ import annotations

from pathlib import Path

from .bm25 import BM25
from .chroma_store import ChromaStore, contract_collection, kb_collection
from .embedding import Embedder
from .fusion import rrf_fuse

# 模块级单例：跨 build/validate 共享模型与索引，避免重复加载 sentence-transformers。
_embedder: Embedder | None = None
_chroma: ChromaStore | None = None


def _embedder_singleton() -> Embedder:
    global _embedder
    if _embedder is None:
        _embedder = Embedder()
    return _embedder


def _chroma_singleton() -> ChromaStore:
    global _chroma
    if _chroma is None:
        _chroma = ChromaStore()
    return _chroma


def get_embedder() -> Embedder:
    """共享嵌入器单例（构建与检索复用，避免重复加载模型）。"""
    return _embedder_singleton()


def get_chroma() -> ChromaStore:
    """共享 Chroma 存储单例（构建与检索复用，fallback 内存表一致）。"""
    return _chroma_singleton()


def build_kb_index(version_label: str, chunks: list[dict], bm25_dir: str = "data/bm25") -> dict:
    """构建知识库版本索引。

    chunks 元素：{docId, text, sourceType, sourceId, chunkId, articleNo, charStart, charEnd}。
    返回 {collection, chunkCount, degraded}。
    """
    embedder = _embedder_singleton()
    chroma = _chroma_singleton()
    collection = kb_collection(version_label)

    ids = [c["docId"] for c in chunks]
    texts = [c["text"] for c in chunks]
    embeddings = embedder.embed(texts)
    meta_keys = ("sourceType", "sourceId", "chunkId", "articleNo", "charStart", "charEnd")
    metadatas = [{k: c[k] for k in meta_keys if k in c} for c in chunks]
    chroma.upsert(collection, ids, texts, embeddings, metadatas)

    bm = BM25()
    bm.index([(c["docId"], c["text"]) for c in chunks])
    bm.save(Path(bm25_dir) / f"{collection}.json")

    return {
        "collection": collection,
        "chunkCount": len(chunks),
        "degraded": embedder.degraded or chroma.degraded,
        # M2-2：返回实际加载的模型标识/版本（degraded 时版本为 fallback 标识），供 Java 落库。
        "modelName": embedder.model_name,
        "modelVersion": embedder.model_version,
    }


def build_contract_index(version_id: str, blocks: list[dict],
                         bm25_dir: str = "data/bm25") -> dict:
    """构建合同版本索引（供历史合同检索 search_contract_history）。

    blocks 元素：{docId, text, versionId, blockId, seqNo}，其中 docId 形如 ``versionId:blockId``，
    保证跨版本融合召回时文档 ID 全局唯一且可反查定位。返回 {collection, chunkCount, degraded}。
    """
    embedder = _embedder_singleton()
    chroma = _chroma_singleton()
    collection = contract_collection(version_id)

    ids = [b["docId"] for b in blocks]
    texts = [b["text"] for b in blocks]
    embeddings = embedder.embed(texts)
    metadatas = [{"versionId": b["versionId"], "blockId": b["blockId"], "seqNo": b["seqNo"]}
                 for b in blocks]
    chroma.upsert(collection, ids, texts, embeddings, metadatas)

    bm = BM25()
    bm.index([(b["docId"], b["text"]) for b in blocks])
    bm.save(Path(bm25_dir) / f"{collection}.json")

    return {
        "collection": collection,
        "chunkCount": len(blocks),
        "degraded": embedder.degraded or chroma.degraded,
        "modelName": embedder.model_name,
        "modelVersion": embedder.model_version,
    }


def validate_kb_index(version_label: str, sample_chunks: list[dict],
                      bm25_dir: str = "data/bm25", top_k: int = 5) -> dict:
    """抽样自检索对账：每个样本以其前 20 字为查询，应能在融合结果中命中自身。

    sample_chunks 元素：{docId, text}。返回 {validationStatus, details}。
    """
    embedder = _embedder_singleton()
    chroma = _chroma_singleton()
    collection = kb_collection(version_label)

    path = Path(bm25_dir) / f"{collection}.json"
    bm = BM25.load(path) if path.exists() else BM25()

    checked = matched = 0
    for c in sample_chunks:
        query = c["text"][:20]
        embedding = embedder.embed([query])[0]
        vector_ranked = [doc_id for doc_id, _ in chroma.query(collection, embedding, top_k)]
        bm25_ranked = [doc_id for doc_id, _ in bm.search(query, top_k)]
        fused = rrf_fuse([vector_ranked, bm25_ranked], top_n=top_k)
        hits = {doc_id for doc_id, _ in fused}
        checked += 1
        if c["docId"] in hits:
            matched += 1

    passed = checked > 0 and matched == checked
    return {
        "validationStatus": "PASSED" if passed else "FAILED",
        "details": {"checked": checked, "matched": matched},
    }
