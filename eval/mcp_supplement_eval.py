"""阶段⑥ MCP 补查臂：对审查五维度的法律主题直查北大法宝 search_law_articles。

衡量「真实 DeepSeek 审查 + MCP 补查」中 MCP 的补查召回：每个维度用一个法律主题查询，
记录命中条数与首条法规标题/条号，判定是否命中相关法规（供审查结果补法源引用）。
说明：MCP 补查不改变五项判断（RISK/NO_ISSUE），只对 RISK 项补法规引用，故本臂与
run_review_experiment.py 的准确率不直接相加，单列补查召回。

用法（需 .env 提供 MCP_BASE_URL/MCP_ENDPOINT/MCP_TOKEN）：
    uv run python eval/mcp_supplement_eval.py
"""
import asyncio
import json
import os
import sys
from pathlib import Path

from mcp import ClientSession
from mcp.client.streamable_http import streamablehttp_client

ROOT = Path(__file__).resolve().parents[1]

# 审查五维度 → 法律主题（对应合同审查中该维度的法规补查方向）
QUERIES = {
    "PAYMENT": "合同付款义务 逾期付款 违约责任",
    "DELIVERY": "合同履行 交付标的物 履行期限",
    "ACCEPTANCE": "合同验收 质量异议 检验期间",
    "IP": "技术开发合同 知识产权归属 技术成果",
    "LIABILITY": "违约责任 赔偿范围 违约金",
}


def load_env() -> dict:
    env = dict(os.environ)
    env_file = ROOT / ".env"
    if env_file.exists():
        for line in env_file.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            env.setdefault(k.strip(), v.strip())
    return env


def parse_hits(result) -> list:
    """从 call_tool 结果取 result[]（优先 structuredContent，回落 text）。"""
    sc = getattr(result, "structuredContent", None) or {}
    if isinstance(sc, dict) and isinstance(sc.get("result"), list):
        return sc["result"]
    if sc and isinstance(sc, dict) and isinstance(sc.get("data"), list):
        return sc["data"]
    content = getattr(result, "content", None) or []
    for item in content:
        text = getattr(item, "text", None)
        if text:
            try:
                obj = json.loads(text)
                if isinstance(obj, dict) and isinstance(obj.get("result"), list):
                    return obj["result"]
            except (ValueError, TypeError):
                continue
    return []


async def run():
    env = load_env()
    url = env["MCP_BASE_URL"].rstrip("/") + env["MCP_ENDPOINT"]
    headers = {"Authorization": f"Bearer {env['MCP_TOKEN']}"}
    rows = {}
    async with streamablehttp_client(url, headers=headers) as (read, write, _):
        async with ClientSession(read, write) as session:
            await session.initialize()
            for dim, query in QUERIES.items():
                try:
                    result = await session.call_tool("search_law_articles", {"query_text": query})
                    hits = parse_hits(result)
                    top = {}
                    if hits:
                        h0 = hits[0]
                        top = {
                            "law_title": h0.get("law_title"),
                            "article_label": h0.get("article_label"),
                            "timeliness": h0.get("timeliness"),
                        }
                    rows[dim] = {"query": query, "hits": len(hits), "top": top}
                    print(f"{dim:10s} 命中 {len(hits):2d}  首条={top.get('law_title','')} "
                          f"{top.get('article_label','')} [{top.get('timeliness','')}]")
                except Exception as exc:  # noqa: BLE001 — 单维度失败不中断其余
                    rows[dim] = {"query": query, "hits": 0, "error": str(exc)}
                    print(f"{dim:10s} 失败：{exc}")
    total_hits = sum(r.get("hits", 0) for r in rows.values())
    print(f"\n===== MCP 补查：5 维度合计命中 {total_hits} 条 =====")
    out = ROOT / "datasets" / "eval" / "mcp-supplement-v1.json"
    out.write_text(json.dumps({"provider": "PKULAW_MCP", "tool": "search_law_articles",
                               "rows": rows, "total_hits": total_hits},
                              ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"报告写入：{out}")


if __name__ == "__main__":
    try:
        asyncio.run(run())
    except KeyError as e:
        print(f"缺少环境变量 {e}，请确认 .env 已配置 MCP_BASE_URL/MCP_ENDPOINT/MCP_TOKEN", file=sys.stderr)
        sys.exit(2)
