"""模拟法律 MCP 服务（阶段⑤ T5.1）。

用官方 mcp Python SDK（FastMCP）走**真实 MCP 协议**（FR-EXT-002，不得自造伪协议），
Streamable HTTP 暴露于 127.0.0.1:8200。提供单一远端工具：

- ``search_law_articles(query_text)`` —— 按关键词检索北大法宝条文；``query_text`` 为
  条文 ``gid`` 时精确返回单条（供 ``get_legal_reference`` 复用取全文）。

数据来自 ``fixtures.json``（演示夹具，公开法律法规条文摘录，非法律意见）。

环境变量：

- ``MOCK_MCP_HOST`` / ``MOCK_MCP_PORT`` —— 监听地址（默认 127.0.0.1:8200）；
- ``MOCK_MCP_TOKEN`` —— Bearer Token；未设置则不启用鉴权；
- ``MOCK_MCP_FAIL_MODE`` —— 故障注入：``auth``（401）、``rate_limit``（429）、
  ``timeout``（超时）、``schema_changed``（字段变化）、``no_content``（缺正文）；
- ``MOCK_MCP_TIMEOUT_SECONDS`` —— ``timeout`` 模式的阻塞秒数（默认 30）。

运行：``python -m mcp_mock.server`` 或 ``python mcp_mock/server.py``。
"""

from __future__ import annotations

import asyncio
import json
import os
from pathlib import Path

from mcp.server.auth.provider import AccessToken
from mcp.server.auth.settings import AuthSettings
from mcp.server.fastmcp import FastMCP

FIXTURES_PATH = Path(__file__).with_name("fixtures.json")

ENV_HOST = "MOCK_MCP_HOST"
ENV_PORT = "MOCK_MCP_PORT"
ENV_TOKEN = "MOCK_MCP_TOKEN"
ENV_FAIL_MODE = "MOCK_MCP_FAIL_MODE"
ENV_TIMEOUT_SECONDS = "MOCK_MCP_TIMEOUT_SECONDS"

# 故障模式取值（与 Java 侧 MCP 错误分类一一对应）
FAIL_AUTH = "auth"                      # 401/403：鉴权失败
FAIL_RATE_LIMIT = "rate_limit"          # 429：限流
FAIL_TIMEOUT = "timeout"                # 超时：阻塞超过客户端超时
FAIL_SCHEMA_CHANGED = "schema_changed"  # 字段变化：响应字段名漂移
FAIL_NO_CONTENT = "no_content"          # 缺正文：content 为空

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 8200


def _fail_mode() -> str:
    return os.environ.get(ENV_FAIL_MODE, "").strip()


def _load_fixtures() -> list[dict]:
    data = json.loads(FIXTURES_PATH.read_text(encoding="utf-8"))
    return data["references"]


class _BearerVerifier:
    """Bearer Token 校验：仅当 token 与 ``MOCK_MCP_TOKEN`` 一致才放行。

    ``fail_mode == auth`` 时强制拒绝（模拟令牌无效/过期），用于触发 401。
    """

    def __init__(self, token: str, fail_mode: str):
        self._token = token
        self._fail_mode = fail_mode

    async def verify_token(self, token: str) -> AccessToken | None:
        if self._fail_mode == FAIL_AUTH:
            return None
        if token == self._token:
            return AccessToken(token=token, client_id="contract-review",
                               scopes=["legal.reference.read"])
        return None


async def _apply_pre_fault(fail_mode: str) -> None:
    """工具调用前注入故障：rate_limit 抛错、timeout 阻塞。"""
    if fail_mode == FAIL_RATE_LIMIT:
        raise RuntimeError("MCP rate limit exceeded (HTTP 429)")
    if fail_mode == FAIL_TIMEOUT:
        seconds = float(os.environ.get(ENV_TIMEOUT_SECONDS, "30"))
        await asyncio.sleep(seconds)


def build_server() -> FastMCP:
    """构建 FastMCP 服务实例（可测试；未调用 ``run``）。"""
    fail_mode = _fail_mode()
    host = os.environ.get(ENV_HOST, DEFAULT_HOST)
    port = int(os.environ.get(ENV_PORT, str(DEFAULT_PORT)))
    token = os.environ.get(ENV_TOKEN, "")

    # Bearer 鉴权：配置 token 或 auth 故障模式下启用；FastMCP 要求 token_verifier 与 auth 成对出现。
    verifier = None
    auth_settings = None
    if token or fail_mode == FAIL_AUTH:
        verifier = _BearerVerifier(token, fail_mode)
        base_url = f"http://{host}:{port}"
        auth_settings = AuthSettings(
            issuer_url=base_url,
            resource_server_url=base_url,
            validate_token_resource=False,  # 演示 TokenVerifier 自校验令牌，不做 RFC 8707 resource 比对
        )

    mcp = FastMCP(
        "legal-mcp",
        instructions="演示法律 MCP 服务：search_law_articles（北大法宝语义）。"
                     "夹具数据（公开法律法规条文摘录），非法律意见。",
        host=host,
        port=port,
        streamable_http_path="/mcp",
        token_verifier=verifier,
        auth=auth_settings,
    )

    fixtures = _load_fixtures()

    def _pkulaw_hit(ref: dict) -> dict:
        """单条夹具 → 北大法宝 search_law_articles 命中项（不含内部 keywords）。"""
        return {
            "gid": ref["gid"],
            "law_title": ref["law_title"],
            "article_label": ref.get("article_label"),
            "timeliness": ref.get("timeliness"),
            "article_content": ref.get("article_content", ""),
            "issue_department": ref.get("issue_department"),
            "issue_date": ref.get("issue_date"),
            "implementation_date": ref.get("implementation_date"),
            "citation": ref.get("citation"),
        }

    @mcp.tool()
    async def search_law_articles(query_text: str) -> dict:
        """按 query_text 检索北大法宝条文（演示夹具）。

        ``query_text`` 为条文 ``gid`` 时精确返回单条（供 get_legal_reference 取全文），
        否则按关键词子串匹配多条。返回 ``{"result": [{gid, law_title, article_label,
        timeliness, article_content, issue_department, issue_date, implementation_date,
        citation}]}``。
        """
        await _apply_pre_fault(fail_mode)
        query_text = (query_text or "").strip()
        exact = [r for r in fixtures if r["gid"] == query_text]
        if exact:
            hits = exact
        else:
            hits = [
                r for r in fixtures
                if query_text in " ".join([
                    r.get("law_title", ""),
                    r.get("article_label", ""),
                    r.get("article_content", ""),
                    " ".join(r.get("keywords", [])),
                ])
            ]
        # schema_changed：字段名漂移（result→items、gid→reference_id、article_content→body）
        if fail_mode == FAIL_SCHEMA_CHANGED:
            return {
                "items": [
                    {
                        "reference_id": r["gid"],
                        "title": r["law_title"],
                        "article_no": r.get("article_label"),
                        "body": r.get("article_content", ""),
                    }
                    for r in hits
                ]
            }
        # no_content：缺正文（article_content 置空）
        if fail_mode == FAIL_NO_CONTENT:
            hits = [{**r, "article_content": ""} for r in hits]
        return {"result": [_pkulaw_hit(r) for r in hits]}

    return mcp


def main() -> None:
    """启动 Streamable HTTP 服务（阻塞）。"""
    mcp = build_server()
    mcp.run(transport="streamable-http")


if __name__ == "__main__":
    main()
