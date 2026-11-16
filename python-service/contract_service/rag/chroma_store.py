"""Chroma 向量存储（阶段③ T3.1）。

- 知识库按版本建集合 ``kb-{label}-{id8}``；
- 合同按版本建集合 ``contract-{version_id8}`` 供历史检索；
- PersistentClient 落 ``data/chroma``；Chroma 不可用时降级为进程内暴力余弦检索
  （仅开发/离线，界面必须标识）。
"""
from __future__ import annotations

import hashlib
import logging
import math
import os
import re
from pathlib import Path

logger = logging.getLogger("contract_service.rag")


def _collection_name(kind: str, label_or_id: str) -> str:
    # 防路径遍历/非法集合名：仅保留字母数字、下划线、连字符（并去首尾连字符），
    # 恶意 ``../``、反斜杠等一律折叠为 ``-``；正常 versionLabel/versionId（如 v1、2026-11-16）结果不变。
    raw = str(label_or_id)
    slug = re.sub(r"[^A-Za-z0-9_-]+", "-", raw).strip("-")
    if not slug:
        # 全非 ASCII（如中文标签）不得统一折叠为 unnamed，否则不同标签撞同一集合/索引文件；
        # 用 SHA-1 前 12 位既保证集合名合法又保证不同标签唯一。
        slug = hashlib.sha1(raw.encode("utf-8")).hexdigest()[:12]
    return f"{kind}-{slug}-{slug[-8:]}"


def kb_collection(label: str) -> str:
    return _collection_name("kb", label)


def contract_collection(version_id: str) -> str:
    return _collection_name("contract", version_id)


class ChromaStore:
    def __init__(self, persist_dir: str | None = None):
        # 部署期用 CHROMA_DIR 指向持久卷绝对路径；默认相对项目根，仅适合本机开发。
        self.persist_dir = Path(persist_dir or os.getenv("CHROMA_DIR", "data/chroma"))
        self._client = None
        self._fallback: dict[str, dict[str, list[float]]] = {}
        self._degraded = False

    @property
    def degraded(self) -> bool:
        return self._degraded

    def _load(self):
        if self._client is None:
            import chromadb
            self._client = chromadb.PersistentClient(path=str(self.persist_dir))
        return self._client

    def upsert(self, collection: str, ids: list[str], texts: list[str],
               embeddings: list[list[float]], metadatas: list[dict]) -> None:
        try:
            col = self._load().get_or_create_collection(collection)
            col.upsert(ids=ids, documents=texts, embeddings=embeddings, metadatas=metadatas)
        except Exception as exc:
            self._degraded = True
            logger.warning("Chroma upsert 失败，降级内存余弦检索（collection=%s）：%s",
                           collection, exc)
            table = self._fallback.setdefault(collection, {})
            for i, doc_id in enumerate(ids):
                table[doc_id] = embeddings[i]

    def query(self, collection: str, embedding: list[float], top_k: int = 10,
              where: dict | None = None) -> list[tuple[str, float]]:
        """返回 [(doc_id, score), ...] 按相似度降序（score 越大越相关）。"""
        try:
            col = self._load().get_or_create_collection(collection)
            res = col.query(query_embeddings=[embedding], n_results=top_k,
                            where=where, include=["metadatas", "distances"])
            ids = res.get("ids", [[]])[0]
            distances = res.get("distances", [[]])[0]
            return [(doc_id, 1.0 / (1.0 + float(dist))) for doc_id, dist in zip(ids, distances)]
        except Exception as exc:
            self._degraded = True
            logger.warning("Chroma query 失败，降级内存余弦检索（collection=%s）：%s",
                           collection, exc)
            table = self._fallback.get(collection, {})
            scored = [(doc_id, self._cosine(embedding, vec)) for doc_id, vec in table.items()]
            scored.sort(key=lambda kv: -kv[1])
            return scored[:top_k]

    @staticmethod
    def _cosine(a: list[float], b: list[float]) -> float:
        dot = sum(x * y for x, y in zip(a, b))
        na = math.sqrt(sum(x * x for x in a)) or 1.0
        nb = math.sqrt(sum(y * y for y in b)) or 1.0
        return dot / (na * nb)
