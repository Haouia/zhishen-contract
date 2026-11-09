"""检索调参评测（阶段③ T3.5）。

对开发样本知识库跑 keyword（BM25）/ vector（向量）/ hybrid（RRF 融合）三组检索，
同时输出两类指标并写入对比报告 ``docs/retrieval-tuning-v1.md``：

- **自检索对账 Recall@5**：chunk 前 20 字查询召回自身，仅验证检索管线连通；
- **真实 Recall@5**：以开发题金标 ``expectedDocIds`` 为 ground truth，衡量语义区分度。

- 降级说明：未安装 ``sentence-transformers`` / ``chromadb``（rag 可选组）时，
  Embedder/Chroma 自动降级为确定性字符计数嵌入与内存暴力余弦，仅用于开发对比，
  报告会显著标注 ``degraded``，不得伪装真实索引。
- 开发集（演示夹具）与阶段⑥评测集（12 合同 + 70 题带 ground truth）边界明确，本脚本
  不宣称评测集通过。

用法：cd eval && uv sync --extra rag && uv run python retrieval_eval.py --set dev --methods keyword,vector,hybrid
"""
from __future__ import annotations

import argparse
import json
import sys
import tempfile
from datetime import date
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "python-service"))

from contract_service.rag.bm25 import BM25  # noqa: E402
from contract_service.rag.chroma_store import ChromaStore, kb_collection  # noqa: E402
from contract_service.rag.embedding import Embedder, MODEL_NAME  # noqa: E402
from contract_service.rag.fusion import rrf_fuse  # noqa: E402

QUERY_PREFIX_CHARS = 20
TOP_K_DEFAULT = 5
RRF_K = 60

# 演示知识库（开发样本）：覆盖验收/付款/交付/知识产权/责任等开发题主题。
# 标注"演示夹具"，仅用于三组方法对比，非真实法规原文。
DEV_KB = [
    {"docId": "snap-labor:0001", "articleNo": "第十条", "sourceType": "LAW",
     "text": "第十条 建立劳动关系，应当订立书面劳动合同。已建立劳动关系，未同时订立书面劳动合同的，应当自用工之日起一个月内订立书面劳动合同。"},
    {"docId": "snap-labor:0002", "articleNo": "第二十六条", "sourceType": "LAW",
     "text": "第二十六条 下列劳动合同无效或者部分无效：以欺诈、胁迫的手段或者乘人之危，使对方在违背真实意思的情况下订立或者变更劳动合同的。"},
    {"docId": "snap-civil:0001", "articleNo": "第四百七十条", "sourceType": "LAW",
     "text": "第四百七十条 合同的内容由当事人约定，一般包括当事人的姓名或者名称和住所、标的、数量、质量、价款或者报酬、履行期限、地点和方式、违约责任、解决争议的方法。"},
    {"docId": "snap-civil:0002", "articleNo": "第五百零九条", "sourceType": "LAW",
     "text": "第五百零九条 当事人应当按照约定全面履行自己的义务。当事人应当遵循诚信原则，根据合同的性质、目的和交易习惯履行通知、协助、保密等义务。"},
    {"docId": "snap-civil:0003", "articleNo": "第五百七十七条", "sourceType": "LAW",
     "text": "第五百七十七条 当事人一方不履行合同义务或者履行合同义务不符合约定的，应当承担继续履行、采取补救措施或者赔偿损失等违约责任。"},
    {"docId": "snap-civil:0004", "articleNo": "第五百八十五条", "sourceType": "LAW",
     "text": "第五百八十五条 当事人可以约定一方违约时应当根据违约情况向对方支付一定数额的违约金，也可以约定因违约产生的损失赔偿额的计算方法。"},
    {"docId": "snap-guide:0001", "articleNo": None, "sourceType": "COMMERCIAL_HANDBOOK",
     "text": "技术开发合同验收标准应当约定明确的验收指标、验收期限与验收方式，未约定或约定不明的，应当视为未通过验收。"},
    {"docId": "snap-guide:0002", "articleNo": None, "sourceType": "COMMERCIAL_HANDBOOK",
     "text": "逾期付款的违约责任通常包含逾期利息的计算基数、利率标准与起算时点，必要时约定宽限期与催告程序。"},
    {"docId": "snap-guide:0003", "articleNo": None, "sourceType": "COMMERCIAL_HANDBOOK",
     "text": "交付范围应当以附件清单或工作说明书为准，明确交付物、数量、格式与交付地点，避免口头约定。"},
    {"docId": "snap-guide:0004", "articleNo": None, "sourceType": "COMMERCIAL_HANDBOOK",
     "text": "成果知识产权归属应当区分既有技术与新开发成果，分别约定权属、许可范围与后续使用限制。"},
]


def load_dev_questions() -> list[dict]:
    """读取 30 道开发题中的 knowledge 题（定性样例查询）。"""
    path = ROOT / "datasets" / "dev" / "questions.json"
    if not path.exists():
        return []
    data = json.loads(path.read_text(encoding="utf-8"))
    return [q for q in data if q.get("type") == "knowledge"]


def load_dev_gold() -> list[dict]:
    """读取带检索金标（expectedDocIds）的开发题，用于「真实 Recall@5」计算。

    与「自检索对账」（chunk 前 N 字查询召回自身，仅验证检索管线连通）不同，
    真实 Recall@5 以人工标注的 docId 为 ground truth，衡量语义检索区分度。
    """
    return [q for q in load_dev_questions() if q.get("expectedDocIds")]


def build_index(chunks: list[dict], workdir: str):
    """构建 BM25 + Chroma 索引（返回用于三组检索的组件）。"""
    embedder = Embedder()
    chroma = ChromaStore(persist_dir=str(Path(workdir) / "chroma"))
    collection = kb_collection("dev-v1")

    bm = BM25()
    bm.index([(c["docId"], c["text"]) for c in chunks])

    ids = [c["docId"] for c in chunks]
    texts = [c["text"] for c in chunks]
    embeddings = embedder.embed(texts)
    metadatas = [{k: c[k] for k in ("sourceType", "articleNo") if k in c} for c in chunks]
    chroma.upsert(collection, ids, texts, embeddings, metadatas)
    return embedder, chroma, collection, bm


def rank(method: str, query: str, embedder, chroma, collection, bm, top_k: int) -> list[str]:
    """按方法返回按相关性降序的 docId 列表。"""
    if method == "keyword":
        return [doc_id for doc_id, _ in bm.search(query, top_k)]
    if method == "vector":
        embedding = embedder.embed([query])[0]
        return [doc_id for doc_id, _ in chroma.query(collection, embedding, top_k)]
    if method == "hybrid":
        embedding = embedder.embed([query])[0]
        vector_ranked = [doc_id for doc_id, _ in chroma.query(collection, embedding, top_k)]
        keyword_ranked = [doc_id for doc_id, _ in bm.search(query, top_k)]
        return [doc_id for doc_id, _ in rrf_fuse([vector_ranked, keyword_ranked], k=RRF_K, top_n=top_k)]
    raise SystemExit(f"未知方法：{method}（仅支持 keyword/vector/hybrid）")


def self_retrieval_recall(chunks, embedder, chroma, collection, bm, methods, top_k) -> dict[str, float]:
    """自检索对账：chunk 前 20 字查询，统计三组各自 top-k 召回自身的比例。"""
    recall = {m: 0 for m in methods}
    for c in chunks:
        query = c["text"][:QUERY_PREFIX_CHARS]
        for m in methods:
            if c["docId"] in rank(m, query, embedder, chroma, collection, bm, top_k):
                recall[m] += 1
    return {m: recall[m] / max(1, len(chunks)) for m in methods}


def real_recall(gold_questions, embedder, chroma, collection, bm, methods, top_k) -> dict[str, float]:
    """真实 Recall@5：以开发题金标（expectedDocIds）为 ground truth，top-k 命中任一金标即计 1。"""
    recall = {m: 0 for m in methods}
    for q in gold_questions:
        expected = set(q["expectedDocIds"])
        for m in methods:
            hits = set(rank(m, q["question"], embedder, chroma, collection, bm, top_k))
            if hits & expected:
                recall[m] += 1
    n = max(1, len(gold_questions))
    return {m: recall[m] / n for m in methods}


def sample_queries(questions, embedder, chroma, collection, bm, methods, top_k, limit=5) -> list[dict]:
    """开发题定性样例：打印三组 top-k docId（无 ground truth，仅人工对比）。"""
    rows = []
    for q in questions[:limit]:
        row = {"id": q["id"], "question": q["question"], "methods": {}}
        for m in methods:
            row["methods"][m] = rank(m, q["question"], embedder, chroma, collection, bm, top_k)
        rows.append(row)
    return rows


def write_report(out: Path, methods, recall, real, degraded, top_k, samples, gold_count) -> None:
    lines = [
        "# 检索调参对比报告 v1",
        "",
        f"- 生成日期：{date.today().isoformat()}",
        f"- 方法：{', '.join(methods)}（top_k={top_k}）",
        f"- 评测方式：自检索对账（chunk 前 {QUERY_PREFIX_CHARS} 字查询召回自身） + 真实 Recall@5（开发题金标 {gold_count} 题）",
        f"- 嵌入模型：{MODEL_NAME}",
        f"- 降级状态：{'是（字符计数嵌入 + 内存余弦，仅开发对比）' if degraded else '否（真实 bge 嵌入 + Chroma）'}",
        f"- RRF k={RRF_K}；BM25 k1=1.5, b=0.75",
        "",
        "## 自检索对账 Recall@5（管线验证，非语义区分度）",
        "",
        "> 以每个 chunk 前 20 字为查询，统计「召回自身」的比例，仅验证检索管线连通。",
        "",
        "| 方法 | Recall@5 |",
        "|---|---|",
    ]
    for m in methods:
        lines.append(f"| {m} | {recall[m]:.4f} |")
    lines += [
        "",
        "## 真实 Recall@5（开发集金标，语义区分度）",
        "",
        f"> 以 {gold_count} 道带 expectedDocIds 金标的开发题为 ground truth，top-k 命中任一金标即计 1。",
        "> 开发集为演示夹具，非阶段⑥评测集（12 合同 + 70 题）。",
        "",
        "| 方法 | Recall@5 |",
        "|---|---|",
    ]
    for m in methods:
        lines.append(f"| {m} | {real[m]:.4f} |")
    lines += [
        "",
        "## 开发题定性样例（前 5 题，仅人工对比 top-5 docId）",
        "",
    ]
    for s in samples:
        lines.append(f"### {s['id']} · {s['question']}")
        lines.append("")
        for m in methods:
            lines.append(f"- **{m}**: `{s['methods'][m]}`")
        lines.append("")
    lines += [
        "## 结论",
        "",
        "- 「自检索对账 Recall@5」只证明检索管线连通，不代表语义区分度；语义质量以「真实 Recall@5」为准。",
        "- 本报告基于开发样本（演示夹具）；真实评测集（12 合同 + 70 题带 ground truth）阶段⑥才编制。",
    ]
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="检索调参评测（阶段③ T3.5）")
    parser.add_argument("--set", default="dev", help="样本集（当前仅 dev）")
    parser.add_argument("--methods", default="keyword,vector,hybrid",
                        help="逗号分隔的对比方法：keyword/vector/hybrid")
    parser.add_argument("--top-k", type=int, default=TOP_K_DEFAULT)
    parser.add_argument("--out", default=str(ROOT / "docs" / "retrieval-tuning-v1.md"))
    args = parser.parse_args()

    methods = [m.strip() for m in args.methods.split(",") if m.strip()]
    if not methods:
        raise SystemExit("--methods 至少一项")

    chunks = DEV_KB
    gold = load_dev_gold()
    with tempfile.TemporaryDirectory() as workdir:
        embedder, chroma, collection, bm = build_index(chunks, workdir)
        recall = self_retrieval_recall(chunks, embedder, chroma, collection, bm, methods, args.top_k)
        real = real_recall(gold, embedder, chroma, collection, bm, methods, args.top_k)
        samples = sample_queries(load_dev_questions(), embedder, chroma, collection, bm,
                                 methods, args.top_k)
        degraded = embedder.degraded or chroma.degraded

    print(f"检索调参评测（{args.set}）：")
    print("  自检索对账 Recall@5（管线验证）：")
    for m in methods:
        print(f"    {m:8s} = {recall[m]:.4f}")
    print(f"  真实 Recall@5（开发集金标 {len(gold)} 题）：")
    for m in methods:
        print(f"    {m:8s} = {real[m]:.4f}")
    print(f"  降级状态：{'degraded' if degraded else 'real'}")
    out = Path(args.out)
    write_report(out, methods, recall, real, degraded, args.top_k, samples, len(gold))
    print(f"报告已写入：{out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
