"""模拟法律 MCP 服务测试（阶段⑤ T5.1）。

协议层：真实 MCP 协议（FastMCP Streamable HTTP）——initialize / tools/list / 工具调用。
故障注入：auth(401) / rate_limit(429) / timeout / schema_changed / no_content。

每例以子进程启动 ``mcp_mock/server.py``，用官方 ``mcp.client`` 连接，走真实协议。
"""

from __future__ import annotations

import asyncio
import json
import os
import socket
import subprocess
import sys
import time
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]  # python-service
SERVER = ROOT / "mcp_mock" / "server.py"


def _free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class _MockServer:
    def __init__(self, fail_mode: str = "", token: str = "", timeout_seconds: str = "3"):
        self.port = _free_port()
        env = {
            **os.environ,
            "MOCK_MCP_HOST": "127.0.0.1",
            "MOCK_MCP_PORT": str(self.port),
            "MOCK_MCP_TOKEN": token,
            "MOCK_MCP_FAIL_MODE": fail_mode,
            "MOCK_MCP_TIMEOUT_SECONDS": timeout_seconds,
        }
        self.proc = subprocess.Popen(
            [sys.executable, str(SERVER)],
            env=env,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        self._wait_ready()

    def _wait_ready(self) -> None:
        for _ in range(100):
            if self.proc.poll() is not None:
                raise RuntimeError("模拟 MCP 服务启动失败")
            try:
                with socket.create_connection(("127.0.0.1", self.port), timeout=0.2):
                    time.sleep(0.3)  # 等 FastMCP 完成路由挂载
                    return
            except OSError:
                time.sleep(0.05)
        raise RuntimeError("模拟 MCP 服务未就绪")

    def close(self) -> None:
        self.proc.terminate()
        try:
            self.proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.proc.kill()

    @property
    def url(self) -> str:
        return f"http://127.0.0.1:{self.port}/mcp"


@pytest.fixture
def server():
    srv = _MockServer()
    try:
        yield srv
    finally:
        srv.close()


async def _list_tool_names(url: str, token: str = "", timeout: float = 30) -> list[str]:
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    async with _client(url, headers, timeout) as session:
        await session.initialize()
        result = await session.list_tools()
        return [t.name for t in result.tools]


async def _call_tool(url: str, name: str, args: dict, token: str = "", timeout: float = 30):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    async with _client(url, headers, timeout) as session:
        await session.initialize()
        return await session.call_tool(name, args)


def _payload(result) -> dict:
    """从工具结果提取结构化 dict：优先 structuredContent，否则解析首个 text 块的 JSON。"""
    if getattr(result, "structuredContent", None):
        return result.structuredContent
    if getattr(result, "content", None):
        first = result.content[0]
        if hasattr(first, "text"):
            return json.loads(first.text)
    raise AssertionError(f"工具结果无结构化内容：{result}")


def _client(url, headers, timeout):
    from contextlib import asynccontextmanager

    @asynccontextmanager
    async def _cm():
        import httpx
        from mcp.client.session import ClientSession
        from mcp.client.streamable_http import streamable_http_client
        client = httpx.AsyncClient(headers=headers or None, timeout=timeout)
        async with client:
            async with streamable_http_client(url, http_client=client) as (r, w, _):
                async with ClientSession(r, w) as session:
                    yield session
    return _cm()


# ── 协议层 ────────────────────────────────────────────────


def test_tools_list_and_search(server):
    async def run():
        names = await _list_tool_names(server.url)
        assert names == ["search_law_articles"], names

        result = await _call_tool(server.url, "search_law_articles",
                                  {"query_text": "违约金"})
        assert not result.isError, result
        payload = _payload(result)
        assert "result" in payload
        gids = {r["gid"] for r in payload["result"]}
        assert "civil-585" in gids  # 违约金 → 民法典 585 条

    asyncio.run(run())


def test_get_legal_reference_full_text(server):
    async def run():
        # get_legal_reference 复用 search_law_articles，query_text 为 gid 时精确返回单条
        result = await _call_tool(server.url, "search_law_articles", {"query_text": "civil-577"})
        assert not result.isError, result
        hits = _payload(result)["result"]
        assert len(hits) == 1
        assert hits[0]["gid"] == "civil-577"
        assert hits[0]["timeliness"] == "IN_FORCE"
        assert "违约责任" in hits[0]["article_content"]

    asyncio.run(run())


def test_get_legal_reference_missing(server):
    async def run():
        # 不存在的 gid 按搜索语义返回空结果（非 MCP 错误）
        result = await _call_tool(server.url, "search_law_articles", {"query_text": "nope"})
        assert not result.isError, result
        assert _payload(result)["result"] == []

    asyncio.run(run())


# ── 故障注入 ──────────────────────────────────────────────


def test_fault_auth_rejects_bad_token():
    srv = _MockServer(token="secret")
    try:
        with pytest.raises(Exception):
            asyncio.run(_list_tool_names(srv.url, token="wrong", timeout=5))
    finally:
        srv.close()


def test_fault_auth_accepts_good_token():
    srv = _MockServer(token="secret")
    try:
        names = asyncio.run(_list_tool_names(srv.url, token="secret", timeout=5))
        assert "search_law_articles" in names
    finally:
        srv.close()


def test_fault_rate_limit_returns_error():
    srv = _MockServer(fail_mode="rate_limit")
    try:
        result = asyncio.run(
            _call_tool(srv.url, "search_law_articles", {"query_text": "合同"}))
        assert result.isError, "限流模式应返回 MCP 错误"
    finally:
        srv.close()


def test_fault_schema_changed():
    srv = _MockServer(fail_mode="schema_changed")
    try:
        result = asyncio.run(
            _call_tool(srv.url, "search_law_articles", {"query_text": "合同"}))
        payload = _payload(result)
        assert "result" not in payload and "items" in payload, "字段名漂移为 items"
        assert "reference_id" in payload["items"][0], "字段名漂移为 reference_id"
    finally:
        srv.close()


def test_fault_no_content():
    srv = _MockServer(fail_mode="no_content")
    try:
        result = asyncio.run(
            _call_tool(srv.url, "search_law_articles", {"query_text": "civil-577"}))
        payload = _payload(result)
        assert payload["result"][0]["article_content"] == "", "缺正文模式 article_content 应为空"
    finally:
        srv.close()


def test_fault_timeout():
    srv = _MockServer(fail_mode="timeout", timeout_seconds="5")
    try:
        async def run():
            async with _client(srv.url, {}, 30) as session:
                await session.initialize()
                # 工具阻塞 5s，客户端 1s 超时 → asyncio.TimeoutError
                await asyncio.wait_for(
                    session.call_tool("search_law_articles",
                                      {"query_text": "合同"}),
                    timeout=1)

        with pytest.raises(Exception):
            asyncio.run(run())
    finally:
        srv.close()
