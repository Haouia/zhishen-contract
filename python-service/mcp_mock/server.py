"""模拟法律 MCP 服务（阶段⑤ T5.1）。

用官方 mcp Python SDK（FastMCP）走**真实 MCP 协议**（FR-EXT-002，不得自造伪协议），
Streamable HTTP 暴露于 127.0.0.1:8200。提供两个远端工具：

- ``search_legal_references(query, filters)`` —— 按关键词检索公开法律法规条文摘录；
- ``get_legal_reference(ref_id)`` —— 读取单条条文全文。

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
        instructions="演示法律 MCP 服务：search_legal_references / get_legal_reference。"
                     "夹具数据（公开法律法规条文摘录），非法律意见。",
        host=host,
        port=port,
        streamable_http_path="/mcp",
        token_verifier=verifier,
        auth=auth_settings,
    )

    fixtures = _load_fixtures()

    @mcp.tool()
    async def search_legal_references(query: str, filters: dict | None = None) -> dict:
        """按关键词检索公开法律法规条文摘录（演示夹具）。

        返回 ``{"results": [{ref_id, title, article_no, effect_status, snippet}]}``。
        ``filters`` 支持 ``title``（子串）与 ``effect_status``（精确）。
        """
        await _apply_pre_fault(fail_mode)
        filters = filters or {}
        results = []
        for ref in fixtures:
            haystack = " ".join([
                ref.get("title", ""),
                ref.get("article_no", ""),
                ref.get("content", ""),
                " ".join(ref.get("keywords", [])),
            ])
            if query and query not in haystack:
                continue
            if filters.get("title") and filters["title"] not in ref.get("title", ""):
                continue
            if filters.get("effect_status") and filters["effect_status"] != ref.get("effect_status"):
                continue
            results.append({
                "ref_id": ref["ref_id"],
                "title": ref["title"],
                "article_no": ref.get("article_no"),
                "effect_status": ref.get("effect_status"),
                "snippet": ref.get("content", "")[:100],
            })
        # schema_changed：字段名漂移（results→items、ref_id→reference_id、snippet→body）
        if fail_mode == FAIL_SCHEMA_CHANGED:
            return {
                "items": [
                    {
                        "reference_id": r["ref_id"],
                        "title": r["title"],
                        "article_no": r["article_no"],
                        "effect_status": r["effect_status"],
                        "body": r["snippet"],
                    }
                    for r in results
                ]
            }
        return {"results": results}

    @mcp.tool()
    async def get_legal_reference(ref_id: str) -> dict:
        """读取单条法律条文全文（演示夹具）。"""
        await _apply_pre_fault(fail_mode)
        ref = next((r for r in fixtures if r["ref_id"] == ref_id), None)
        if ref is None:
            raise ValueError(f"未找到条文：{ref_id}")
        content = "" if fail_mode == FAIL_NO_CONTENT else ref.get("content", "")
        # schema_changed：content 字段名漂移为 body
        if fail_mode == FAIL_SCHEMA_CHANGED:
            return {
                "ref_id": ref["ref_id"],
                "title": ref["title"],
                "article_no": ref.get("article_no"),
                "body": content,
            }
        return {
            "ref_id": ref["ref_id"],
            "title": ref["title"],
            "article_no": ref.get("article_no"),
            "issuer": ref.get("issuer"),
            "issue_date": ref.get("issue_date"),
            "effective_date": ref.get("effective_date"),
            "effect_status": ref.get("effect_status"),
            "effect_status_source": ref.get("effect_status_source"),
            "content": content,
        }

    return mcp


def main() -> None:
    """启动 Streamable HTTP 服务（阻塞）。"""
    mcp = build_server()
    mcp.run(transport="streamable-http")


if __name__ == "__main__":
    main()
