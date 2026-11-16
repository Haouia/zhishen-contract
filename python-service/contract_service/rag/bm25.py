"""BM25 关键词检索（阶段③ T3.1）。

jieba 分词 + 标准 Okapi BM25；索引可落盘到 ``data/bm25/``，可从 MySQL 文本重建。
"""
from __future__ import annotations

import json
import math
from collections import Counter
from pathlib import Path
from tempfile import NamedTemporaryFile

import jieba


class BM25:
    """轻量 Okapi BM25（k1=1.5, b=0.75）。"""

    def __init__(self, k1: float = 1.5, b: float = 0.75):
        self.k1 = k1
        self.b = b
        self._docs: dict[str, list[str]] = {}
        self._df: Counter[str, int] = Counter()
        self._avgdl: float = 0.0

    def index(self, docs: list[tuple[str, str]]) -> None:
        """批量建索引：docs 为 [(doc_id, text), ...]。"""
        self._docs = {}
        self._df = Counter()
        total_len = 0
        for doc_id, text in docs:
            tokens = jieba.lcut(text)
            self._docs[doc_id] = tokens
            total_len += len(tokens)
            for token in set(tokens):
                self._df[token] += 1
        self._avgdl = total_len / max(1, len(self._docs))

    def _idf(self, token: str) -> float:
        df = self._df.get(token, 0)
        n = len(self._docs)
        return math.log(1.0 + (n - df + 0.5) / (df + 0.5))

    def search(self, query: str, top_k: int = 10) -> list[tuple[str, float]]:
        """返回 [(doc_id, score), ...] 按分数降序，最多 top_k。"""
        query_tokens = jieba.lcut(query)
        scores: dict[str, float] = {}
        for token in query_tokens:
            idf = self._idf(token)
            if idf == 0.0:
                continue
            for doc_id, tokens in self._docs.items():
                tf = tokens.count(token)
                if tf == 0:
                    continue
                dl = len(tokens)
                norm = tf * (self.k1 + 1) / (tf + self.k1 * (1 - self.b + self.b * dl / self._avgdl))
                scores[doc_id] = scores.get(doc_id, 0.0) + idf * norm
        return sorted(scores.items(), key=lambda kv: -kv[1])[:top_k]

    def save(self, path: str | Path) -> None:
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "k1": self.k1,
            "b": self.b,
            "docs": self._docs,
            "df": dict(self._df),
        }
        temporary = NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False)
        temporary_path = Path(temporary.name)
        try:
            with temporary:
                json.dump(payload, temporary, ensure_ascii=False)
            temporary_path.replace(path)
        finally:
            temporary_path.unlink(missing_ok=True)

    @classmethod
    def load(cls, path: str | Path) -> "BM25":
        payload = json.loads(Path(path).read_text(encoding="utf-8"))
        inst = cls(k1=payload["k1"], b=payload["b"])
        inst._docs = payload["docs"]
        inst._df = Counter(payload["df"])
        inst._avgdl = sum(len(t) for t in inst._docs.values()) / max(1, len(inst._docs))
        return inst
