"""检索服务编排（阶段③ T3.1/T3.4）。

向量 + BM25 双路召回 → RRF 融合 → Redis 版本化缓存（异常回退直查）。
检索数据在索引侧（Chroma / BM25），本模块只读索引，不直连 MySQL。
"""
from __future__ import annotations

from pathlib import Path

from .bm25 import BM25
from .cache import RetrievalCache
from .chroma_store import ChromaStore
from .embedding import Embedder
from .fusion import rrf_fuse


class Retriever:
    def __init__(self, embedder: Embedder | None = None, chroma: ChromaStore | None = None,
                 bm25_dir: str = "data/bm25", cache: RetrievalCache | None = None,
                 retrieval_config_hash: str = "v1"):
        self.embedder = embedder or Embedder()
        self.chroma = chroma or ChromaStore()
        self.bm25_dir = Path(bm25_dir)
        self.cache = cache or RetrievalCache()
        self.retrieval_config_hash = retrieval_config_hash

    @property
    def degraded(self) -> bool:
        """任一派生组件降级（嵌入模型回退 / Chroma 内存回退 / Redis 缓存回退）。"""
        return self.embedder.degraded or self.chroma.degraded or self.cache.degraded

    def retrieve(self, query: str, collections: list[str], *, scope: str,
                 kb_version_id: str | None, contract_version_ids: list[str],
                 top_k: int = 5) -> list[dict]:
        """在给定集合上检索，返回 [{docId, score}, ...] 按融合分数降序。"""
        key = self.cache.key(query, scope, kb_version_id, contract_version_ids,
                             top_k, self.embedder.model_version, self.retrieval_config_hash)
        cached = self.cache.get(key)
        if cached is not None:
            return cached

        embedding = self.embedder.embed([query])[0]
        vector_ranked: list[str] = []
        bm25_ranked: list[str] = []
        for col in collections:
            vector_ranked.extend(doc_id for doc_id, _ in self.chroma.query(col, embedding, top_k))
            bm25_ranked.extend(doc_id for doc_id, _ in self._load_bm25(col).search(query, top_k))

        fused = rrf_fuse([vector_ranked, bm25_ranked], top_n=top_k)
        result = [{"docId": doc_id, "score": round(score, 6)} for doc_id, score in fused]
        self.cache.set(key, result)
        return result

    def _load_bm25(self, collection: str) -> BM25:
        path = self.bm25_dir / f"{collection}.json"
        if path.exists():
            return BM25.load(path)
        return BM25()  # 空索引：无关键词命中
