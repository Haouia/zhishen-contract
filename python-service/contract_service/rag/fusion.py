"""向量 + BM25 结果融合（阶段③ T3.1）。

RRF（Reciprocal Rank Fusion）：分别召回后按排名倒数求和，参数少、口径清晰。
"""
from __future__ import annotations


def rrf_fuse(ranked_lists: list[list[str]], k: int = 60,
             top_n: int = 5) -> list[tuple[str, float]]:
    """融合多路召回（每路为按相关性降序的 doc_id 列表）。

    返回 [(doc_id, rrf_score), ...] 按分数降序，最多 top_n。
    """
    scores: dict[str, float] = {}
    for ranked in ranked_lists:
        for rank, doc_id in enumerate(ranked, start=1):
            scores[doc_id] = scores.get(doc_id, 0.0) + 1.0 / (k + rank)
    return sorted(scores.items(), key=lambda kv: -kv[1])[:top_n]
