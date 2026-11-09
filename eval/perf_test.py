"""阶段⑥ 性能实验（AC-PERF-001/002）：检索 P95、冷/热缓存、并发、Redis 开关。

口径：
- 检索端点 POST /internal/retrieve（scope=contract），向量+BM25 融合 + 版本化 Redis 缓存。
- 冷缓存：首次查询（Redis miss，走直查）；热缓存：重复查询（Redis hit）。
- Redis 开关：热缓存=Redis ON；冷缓存/回退直查=Redis OFF 等价路径（功能回退见 scripts/test-redis-fallback.sh）。
- 并发：对热缓存路径并发 1/5/10。

用法（需 Java+Python 服务已启动，且存在已建索引的合同版本）：
    uv run python eval/perf_test.py [--concurrency 1,5,10]
"""
import argparse
import concurrent.futures
import json
import statistics
import time
import urllib.request

PY = "http://127.0.0.1:8100"
# 已建索引的合同版本（datasets/eval 实验导入；可经 DB 查询 index_status='BUILT' 更换）
CONTRACT_VERSION_ID = "76c5cb88-3eb8-43a5-aaae-914445f5f8c7"
QUERIES = ["付款", "验收", "知识产权", "违约责任", "交付范围"]


def retrieve(query: str, vid: str, top_k: int = 5):
    payload = {"scope": "contract", "contractVersionIds": [vid],
               "query": query, "topK": top_k}
    req = urllib.request.Request(
        PY + "/internal/retrieve",
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json"}, method="POST")
    t0 = time.perf_counter()
    with urllib.request.urlopen(req, timeout=60) as r:
        data = json.loads(r.read())
    return (time.perf_counter() - t0) * 1000.0, len(data.get("hits", []))


def percentile(values, p):
    s = sorted(values)
    return s[min(len(s) - 1, int(p * len(s)))]


def summarize(latencies, label):
    p50 = percentile(latencies, 0.50)
    p95 = percentile(latencies, 0.95)
    p99 = percentile(latencies, 0.99)
    print(f"{label:26s} n={len(latencies)}  P50={p50:7.1f}ms  P95={p95:7.1f}ms  "
          f"P99={p99:7.1f}ms  max={max(latencies):7.1f}ms")
    return {"p50": round(p50, 1), "p95": round(p95, 1), "p99": round(p99, 1),
            "max": round(max(latencies), 1), "mean": round(statistics.mean(latencies), 1)}


def run(concurrency):
    results = {}

    # 冷缓存：每个查询用唯一后缀绕过缓存（首次直查）
    cold = []
    for i, q in enumerate(QUERIES):
        ms, _ = retrieve(f"{q} 冷缓存{i}", CONTRACT_VERSION_ID)
        cold.append(ms)
    results["cold_ms"] = summarize(cold, "冷缓存（Redis miss/直查）")

    # 热缓存：重复同一查询两次，取第二次（命中缓存）
    warm = []
    for q in QUERIES:
        retrieve(q, CONTRACT_VERSION_ID)          # 预热
        ms, _ = retrieve(q, CONTRACT_VERSION_ID)  # 命中
        warm.append(ms)
    # 热缓存多轮以稳定 P95
    warm = []
    for _ in range(20):
        for q in QUERIES:
            ms, _ = retrieve(q, CONTRACT_VERSION_ID)
            warm.append(ms)
    results["warm_ms"] = summarize(warm, "热缓存（Redis hit）")

    # 并发：热缓存路径并发 1/5/10
    results["concurrency"] = {}
    for c in concurrency:
        t0 = time.perf_counter()
        with concurrent.futures.ThreadPoolExecutor(max_workers=c) as pool:
            futures = [pool.submit(retrieve, q, CONTRACT_VERSION_ID)
                       for q in QUERIES * 2]
            lat = [f.result()[0] for f in futures]
        wall = (time.perf_counter() - t0) * 1000.0
        results["concurrency"][c] = {
            "wall_ms": round(wall, 1), "per_req_ms": round(statistics.mean(lat), 1),
            "p95_ms": round(percentile(lat, 0.95), 1),
        }
        print(f"并发 {c:2d}: wall={wall:8.1f}ms  per_req(mean)={statistics.mean(lat):7.1f}ms  "
              f"P95={percentile(lat, 0.95):7.1f}ms")

    out = "datasets/eval/perf-v1.json"
    with open(out, "w", encoding="utf-8") as f:
        json.dump({"endpoint": "POST /internal/retrieve",
                   "contract_version_id": CONTRACT_VERSION_ID,
                   "results": results}, f, ensure_ascii=False, indent=2)
    print(f"\n报告写入：{out}")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--concurrency", default="1,5,10")
    args = ap.parse_args()
    run([int(x) for x in args.concurrency.split(",")])
