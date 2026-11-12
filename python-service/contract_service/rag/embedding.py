"""文本嵌入（阶段③ T3.1）。

默认加载 ``BAAI/bge-small-zh-v1.5``（sentence-transformers）；模型不可用时降级为
确定性字符计数嵌入（仅用于开发/离线测试，界面必须标识，不得伪装真实索引）。
"""
from __future__ import annotations

import logging
import math

logger = logging.getLogger("contract_service.rag")

MODEL_NAME = "BAAI/bge-small-zh-v1.5"
MODEL_VERSION = "bge-small-zh-v1.5"
# 降级（模型不可用）时的明确标识：不冒充 bge，写入 embedding_model_version 供追溯。
FALLBACK_MODEL_VERSION = "char-count-fallback-64"
_FALLBACK_DIM = 64


class Embedder:
    def __init__(self, model_name: str = MODEL_NAME):
        self.model_name = model_name
        self._model = None
        self._degraded = False

    @property
    def model_version(self) -> str:
        """实际加载的嵌入制品版本（写入 knowledge_base_version.embedding_model_version）。

        模型不可用降级时返回 ``char-count-fallback-64``，明确标识，不冒充 bge。
        """
        return FALLBACK_MODEL_VERSION if self._degraded else MODEL_VERSION

    @property
    def degraded(self) -> bool:
        return self._degraded

    def _load(self):
        if self._model is None:
            from sentence_transformers import SentenceTransformer
            self._model = SentenceTransformer(self.model_name)
        return self._model

    def embed(self, texts: list[str]) -> list[list[float]]:
        """批量嵌入，返回与输入等长的向量列表。"""
        if not texts:
            return []
        try:
            vectors = self._load().encode(texts, normalize_embeddings=True)
            return [list(map(float, v)) for v in vectors]
        except Exception as exc:
            # 降级是设计意图（离线可用），但必须留痕：否则“以为在用 bge、实际是字符计数”无从排障。
            self._degraded = True
            logger.warning("嵌入模型不可用，降级为字符计数嵌入（%s）：%s", self.model_name, exc)
            return [self._fallback(t) for t in texts]

    @staticmethod
    def _fallback(text: str) -> list[float]:
        vec = [0.0] * _FALLBACK_DIM
        for ch in text:
            vec[ord(ch) % _FALLBACK_DIM] += 1.0
        norm = math.sqrt(sum(v * v for v in vec)) or 1.0
        return [v / norm for v in vec]
