"""Redis 检索缓存（阶段③ T3.1）。

键 = sha256(canonical(query + 范围 + 版本 + 嵌入模型版本 + 检索配置哈希))，TTL 1h；
仅缓存命中列表，异常回退直查（Redis 不可用不影响事实）。
"""
from __future__ import annotations

import hashlib
import json
import logging
import os
import time

logger = logging.getLogger("contract_service.rag")

# 失败冷却：瞬时故障（Redis 重启/网络抖动）在冷却期后自动重试，避免永久禁用缓存。
FAILED_COOLDOWN_SECONDS = 30


class RetrievalCache:
    def __init__(self, redis_url: str | None = None, ttl: int = 3600,
                 failed_cooldown: float = FAILED_COOLDOWN_SECONDS):
        self.redis_url = redis_url or os.getenv("REDIS_URL", "redis://127.0.0.1:6379/0")
        self.ttl = ttl
        self.failed_cooldown = failed_cooldown
        self._client = None
        self._failed_at: float | None = None

    @property
    def degraded(self) -> bool:
        """缓存当前是否处于失败冷却期（检索回退直查）。"""
        if self._failed_at is None:
            return False
        return (time.monotonic() - self._failed_at) < self.failed_cooldown

    def _cooling_down(self) -> bool:
        if self._failed_at is None:
            return False
        if (time.monotonic() - self._failed_at) >= self.failed_cooldown:
            self._failed_at = None  # 冷却结束，允许重新连接
            return False
        return True

    @staticmethod
    def key(query: str, scope: str, kb_version_id: str | None,
            contract_version_ids: list[str], top_k: int, model_version: str,
            retrieval_config_hash: str) -> str:
        canonical = json.dumps({
            "query": query,
            "scope": scope,
            "kbVersionId": kb_version_id,
            "contractVersionIds": sorted(contract_version_ids),
            "topK": top_k,
            "modelVersion": model_version,
            "retrievalConfigHash": retrieval_config_hash,
        }, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
        return "retr:" + hashlib.sha256(canonical.encode("utf-8")).hexdigest()

    def _load(self):
        if self._client is None:
            import redis
            self._client = redis.Redis.from_url(self.redis_url, socket_timeout=2,
                                                socket_connect_timeout=2)
        return self._client

    def get(self, key: str):
        if self._cooling_down():
            return None
        try:
            raw = self._load().get(key)
            return json.loads(raw) if raw else None
        except Exception as exc:
            logger.warning("Redis 读缓存失败，进入 %.0fs 冷却期（回退直查）：%s",
                           self.failed_cooldown, exc)
            self._failed_at = time.monotonic()
            return None

    def set(self, key: str, value) -> None:
        if self._cooling_down():
            return
        try:
            self._load().setex(key, self.ttl, json.dumps(value, ensure_ascii=False))
        except Exception as exc:
            logger.warning("Redis 写缓存失败，进入 %.0fs 冷却期：%s",
                           self.failed_cooldown, exc)
            self._failed_at = time.monotonic()
