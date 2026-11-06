"""FastAPI 统一错误契约测试（阶段② P-H1/P-H2）。

覆盖：HTTPException 去 detail 包装、422 校验形状、500 未处理异常形状、
agent runId 校验、health 非 2xx 抛错、retrieve 透传 degraded、kb/chunk 内容上限。
"""

import types

import pytest
from fastapi.testclient import TestClient

from contract_service.api import main
from contract_service.gateway_client import GatewayClient, GatewayError


@pytest.fixture
def client():
    # raise_server_exceptions=False：让 500 走统一 handler，便于断言响应体
    return TestClient(main.app, raise_server_exceptions=False)


def _assert_contract(body: dict, code: str):
    assert set(body) == {"code", "message", "details"}, body
    assert "detail" not in body, "错误体不得再被包成 {'detail': ...}"
    assert body["code"] == code


def test_业务错误返回统一契约且无detail包装(client):
    resp = client.post("/internal/retrieve", json={"query": "x", "scope": "bad"})
    assert resp.status_code == 400
    _assert_contract(resp.json(), "VALIDATION_ERROR")


def test_请求校验失败返回422统一契约(client):
    resp = client.post("/internal/agent/start", json={"runId": "包含中文"})
    assert resp.status_code == 422
    body = resp.json()
    _assert_contract(body, "VALIDATION_ERROR")
    assert body["message"] == "请求参数校验失败"
    assert body["details"]["errors"]


def test_缺少runId同样返回422(client):
    resp = client.post("/internal/agent/start", json={})
    assert resp.status_code == 422
    _assert_contract(resp.json(), "VALIDATION_ERROR")


def test_未处理异常返回500统一契约(client, monkeypatch):
    def boom(gateway, rid):
        raise RuntimeError("内部炸了")

    monkeypatch.setattr(main.agent, "start", boom)
    resp = client.post("/internal/agent/start", json={"runId": "run-1"})
    assert resp.status_code == 500
    body = resp.json()
    _assert_contract(body, "INTERNAL_ERROR")
    assert "内部炸了" not in body["message"], "500 不得泄漏内部异常详情"


def test_gateway_health非2xx抛GatewayError(monkeypatch):
    def fake_get(*args, **kwargs):
        return types.SimpleNamespace(
            status_code=503, text="unavailable",
            json=lambda: {"code": "INTERNAL_ERROR", "message": "unavailable"},
        )

    gateway = GatewayClient(base_url="http://gateway.invalid", token="")
    monkeypatch.setattr(gateway, "_client", types.SimpleNamespace(get=fake_get))
    with pytest.raises(GatewayError) as exc:
        gateway.health()
    assert exc.value.code == "INTERNAL_ERROR"


def test_retrieve透传degraded字段(client, monkeypatch):
    class _StubRetriever:
        degraded = True

        def retrieve(self, *args, **kwargs):
            return [{"docId": "c1", "score": 0.5}]

    monkeypatch.setattr(main, "_get_retriever", lambda: _StubRetriever())
    resp = client.post("/internal/retrieve",
                       json={"query": "付款", "scope": "kb", "kbVersionLabel": "kb-v1"})
    assert resp.status_code == 200
    assert resp.json() == {"hits": [{"docId": "c1", "score": 0.5}], "degraded": True}


def test_kb_chunk内容超上限返回422(client):
    resp = client.post("/internal/kb/chunk", json={"content": "字" * 500_001})
    assert resp.status_code == 422
    _assert_contract(resp.json(), "VALIDATION_ERROR")
