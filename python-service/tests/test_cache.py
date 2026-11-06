"""Redis 检索缓存测试（阶段③ T3.1/T3.4）：缓存键五要素隔离 + 不可用回退直查 + 失败冷却复位。"""
import time

from contract_service.rag.cache import RetrievalCache


def test_cache_key五要素逐项隔离():
    base = RetrievalCache.key("付款", "kb", "kb-v1", [], 5, "bge-small-zh-v1.5", "v1")
    assert base.startswith("retr:")

    # 任一要素变化 → 键变化（五要素：query / scope / 版本 / 模型版本 / 检索配置哈希）
    assert RetrievalCache.key("付款X", "kb", "kb-v1", [], 5, "bge-small-zh-v1.5", "v1") != base
    assert RetrievalCache.key("付款", "contract", "kb-v1", [], 5, "bge-small-zh-v1.5", "v1") != base
    assert RetrievalCache.key("付款", "kb", "kb-v2", [], 5, "bge-small-zh-v1.5", "v1") != base
    assert RetrievalCache.key("付款", "kb", "kb-v1", ["c1"], 5, "bge-small-zh-v1.5", "v1") != base
    assert RetrievalCache.key("付款", "kb", "kb-v1", [], 6, "bge-small-zh-v1.5", "v1") != base
    assert RetrievalCache.key("付款", "kb", "kb-v1", [], 5, "other-model", "v1") != base
    assert RetrievalCache.key("付款", "kb", "kb-v1", [], 5, "bge-small-zh-v1.5", "v2") != base

    # 合同版本顺序不影响键（canonical 排序），知识切换后天然隔离
    assert RetrievalCache.key("付款", "kb", "kb-v1", ["c2", "c1"], 5, "bge-small-zh-v1.5", "v1") == \
           RetrievalCache.key("付款", "kb", "kb-v1", ["c1", "c2"], 5, "bge-small-zh-v1.5", "v1")

    # 同参数确定性
    assert RetrievalCache.key("付款", "kb", "kb-v1", [], 5, "bge-small-zh-v1.5", "v1") == base


def test_cache_redis不可用回退直查():
    # 指向不可达端口，模拟停 Redis：get 返回 None（走直查），set 静默降级不抛异常
    cache = RetrievalCache(redis_url="redis://127.0.0.1:1/0")
    assert cache.get("retr:any") is None
    cache.set("retr:any", [{"docId": "c1", "score": 0.5}])
    assert cache.degraded is True


class _FlakyRedis:
    """首次访问抛错、恢复后正常返回的假客户端。"""

    def __init__(self):
        self.calls = 0
        self.fail = True

    def get(self, key):
        self.calls += 1
        if self.fail:
            raise ConnectionError("redis down")
        return None


def test_cache_失败冷却后自动恢复重试():
    cache = RetrievalCache(redis_url="redis://unused", failed_cooldown=0.02)
    fake = _FlakyRedis()
    cache._client = fake

    assert cache.get("retr:any") is None
    assert cache.degraded is True
    assert fake.calls == 1

    # 冷却期内不再尝试连接（避免每次检索都等待超时）
    assert cache.get("retr:any") is None
    assert fake.calls == 1

    # 冷却期结束 → 自动复位并重试，恢复后 degraded 为 False
    time.sleep(0.03)
    fake.fail = False
    assert cache.get("retr:any") is None
    assert fake.calls == 2
    assert cache.degraded is False
