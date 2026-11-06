"""agent LangGraph 流程的集成测试（T1.3）。

覆盖：完整流程到 AWAITING_APPROVAL、interrupt 恢复、重复 approve 幂等、
8 轮 / 16 次工具上限。
"""

import json

import pytest

from contract_agent.agent import approve, start
from contract_agent.model import OfflineModel
from contract_agent.store import Store
from tests._helpers import PARTY, SAMPLE_TEXTS, make_doc, make_valid_review


@pytest.fixture
def store(tmp_path):
    return Store(tmp_path / "ws")


@pytest.fixture
def doc():
    return make_doc(SAMPLE_TEXTS)


@pytest.fixture
def offline_model(doc):
    return OfflineModel(make_valid_review(doc))


def _create_run(store, doc):
    return store.create(doc, b"raw", PARTY, "offline")


def test_full_flow_reaches_approval(store, doc, offline_model):
    rid = _create_run(store, doc)
    result = start(store, rid, offline_model)
    run = store.run(rid)
    assert run["status"] == "AWAITING_APPROVAL"
    assert run["report"] is not None
    assert "error" not in result or result.get("error") is None


def test_approve_resumes_and_completes(store, doc, offline_model):
    rid = _create_run(store, doc)
    start(store, rid, offline_model)
    version = approve(store, rid, offline_model, ["rev1"])
    assert version == 2
    assert store.run(rid)["status"] == "DONE"


def test_approve_idempotent_across_calls(store, doc, offline_model):
    rid = _create_run(store, doc)
    start(store, rid, offline_model)
    v1 = approve(store, rid, offline_model, ["rev1"])
    v2 = approve(store, rid, offline_model, ["rev1"])
    assert v1 == v2


class StubModel:
    """返回固定 tool_calls 的替身模型，用于触发上限。"""

    label = "stub"

    def __init__(self, calls_per_reply=1, tool="read_contract_blocks", args=None):
        self.calls_per_reply = calls_per_reply
        self.tool = tool
        self.args = args or {"block_ids": ["p0001"]}

    def reply(self, rid, step, messages, tools):
        tool_calls = [
            {
                "id": f"call_{step}_{i}",
                "type": "function",
                "function": {"name": self.tool, "arguments": json.dumps(self.args)},
            }
            for i in range(self.calls_per_reply)
        ]
        return {"message": {"role": "assistant", "content": None, "tool_calls": tool_calls},
                "usage": {}, "model": "stub"}


def test_model_round_limit(store, doc):
    rid = _create_run(store, doc)
    result = start(store, rid, StubModel(calls_per_reply=1))
    assert "8 轮" in result.get("error", "")
    assert store.run(rid)["status"] == "FAILED"


def test_tool_call_limit(store, doc):
    rid = _create_run(store, doc)
    # 每轮 3 个 read 调用，累计到第 6 轮 tools_node 时 3+15>16 触发上限（rounds<8）
    result = start(store, rid, StubModel(calls_per_reply=3))
    assert "16 次" in result.get("error", "")
    assert store.run(rid)["status"] == "FAILED"
