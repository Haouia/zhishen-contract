"""LangGraph Agent 编排测试（审计 C4）。

覆盖：审查 interrupt→resume 闭环、模型轮次/工具上限（来自 Java 下发的 limits）、
末位 submit_review 约束、未知工具与非法参数累计错误终止、问答无审批收尾。
全部用假网关，不连 Java/Python 服务，不需要 Docker。
"""

import json
import uuid

import pytest

from contract_service import agent
from contract_service.gateway_client import GatewayError

LIMITS = {"modelRounds": 8, "toolCalls": 16}


def _call(*items):
    """构造模型返回的 assistant 消息（每项为 (工具名, 参数 JSON 字符串)）。"""
    return {"message": {
        "role": "assistant",
        "tool_calls": [
            {"id": f"c{i}", "type": "function",
             "function": {"name": name, "arguments": args}}
            for i, (name, args) in enumerate(items, 1)
        ],
    }}


class FakeGateway:
    """只实现 agent 用到的网关方法；model_call 按预置顺序返回。"""

    def __init__(self, ctx, responses, tool_outputs=None):
        self.ctx = ctx
        self.responses = list(responses)
        self.tool_outputs = tool_outputs or {}
        self.steps = []
        self.tools = []
        self.applied = None

    def run_context(self, rid):
        return self.ctx

    def model_call(self, rid, step, messages, specs):
        self.steps.append(step)
        if not self.responses:
            raise AssertionError("预置模型响应已耗尽：图上出现了额外轮次")
        response = self.responses.pop(0)
        if isinstance(response, Exception):
            raise response
        return response

    def tool_execute(self, rid, name, args):
        self.tools.append((name, args))
        return self.tool_outputs.get(name, {"ok": True})

    def apply_decision(self, rid, accepted):
        self.applied = list(accepted)
        return {"resultVersionId": "child-version-1"}


def _review_ctx(limits=None):
    return {
        "runType": "REVIEW",
        "document": {"name": "合同.docx", "sha256": "sha",
                     "blocks": [{"id": "p0001", "text": "甲方应于验收后付款。"}]},
        "limits": LIMITS if limits is None else limits,
    }


def _question_ctx(limits=None):
    return {
        "runType": "QUESTION",
        "question": {"questionText": "付款期限是多少？", "scopeMode": "CURRENT_CONTRACT"},
        "limits": LIMITS if limits is None else limits,
    }


@pytest.fixture(autouse=True)
def checkpoint_dir(tmp_path, monkeypatch):
    """检查点隔离到临时目录，避免测试间共享 SQLite 线程状态。"""
    monkeypatch.setenv("CHECKPOINT_DIR", str(tmp_path / "ckpt"))
    return tmp_path


def _rid():
    return f"run-{uuid.uuid4()}"


def test_审查提交后进入人工确认():
    rid = _rid()
    report = {"business_status": "PASS", "revision_candidates": []}
    gateway = FakeGateway(_review_ctx(), [_call(("submit_review", "{}"))],
                          {"submit_review": report})

    result = agent.start(gateway, rid)

    assert result["status"] == "INTERRUPTED"
    assert result["report"] == report
    assert gateway.steps == [1]


def test_在线审查将条款议题交给Java(monkeypatch):
    legal_review = {"clauses": [{"id": "p0001"}], "topics": {"PAYMENT": "合同付款"}}
    choices = {"p0001": "PAYMENT"}
    gateway = FakeGateway({**_review_ctx(), "legalReview": legal_review}, [],
                          {"submit_review": {"findings": []}})

    def classify(rid, step, messages, specs):
        assert "clause_topics" in messages[0]["content"]
        assert json.loads(messages[1]["content"])["legal_clause_catalog"] == legal_review
        submit = next(s["function"] for s in specs if s["function"]["name"] == "submit_review")
        assert "clause_topics" in submit["parameters"]["properties"]
        return _call(("submit_review", json.dumps({"clause_topics": choices})))

    monkeypatch.setattr(gateway, "model_call", classify)
    assert agent.start(gateway, _rid())["status"] == "INTERRUPTED"
    assert gateway.tools == [("submit_review", {"clause_topics": choices})]


def test_人工确认后经网关落库并完成():
    rid = _rid()
    gateway = FakeGateway(_review_ctx(), [_call(("submit_review", "{}"))],
                          {"submit_review": {"business_status": "PASS"}})
    assert agent.start(gateway, rid)["status"] == "INTERRUPTED"

    result = agent.resume(gateway, rid, ["rev-1", "rev-2"])

    assert result == {"status": "COMPLETED", "version": "child-version-1"}
    assert gateway.applied == ["rev-1", "rev-2"]


def test_缺少上限配置直接失败():
    gateway = FakeGateway(_review_ctx(limits={}), [_call(("submit_review", "{}"))])

    result = agent.start(gateway, _rid())

    assert result["status"] == "FAILED"
    assert "modelRounds" in result["error"]
    assert gateway.steps == [], "缺少上限时不得发起模型调用"


def test_模型轮次上限来自网关下发():
    gateway = FakeGateway(_review_ctx(limits={"modelRounds": 2, "toolCalls": 16}),
                          [_call(("read_contract_blocks", "{}")),
                           _call(("read_contract_blocks", "{}"))])

    result = agent.start(gateway, _rid())

    assert result["status"] == "FAILED"
    assert "已达到 2 轮模型请求上限" in result["error"]
    assert len(gateway.steps) == 2


def test_工具调用上限按批累计():
    gateway = FakeGateway(_review_ctx(limits={"modelRounds": 8, "toolCalls": 1}),
                          [_call(("read_contract_blocks", "{}"),
                                 ("read_contract_blocks", "{}"))])

    result = agent.start(gateway, _rid())

    assert result["status"] == "FAILED"
    assert "已达到 1 次工具调用上限" in result["error"]
    assert gateway.tools == [], "超限批次不得下发任何工具调用"


def test_提交工具必须为最后一个调用():
    gateway = FakeGateway(_review_ctx(),
                          [_call(("submit_review", "{}"), ("read_contract_blocks", "{}"))])

    result = agent.start(gateway, _rid())

    assert result["status"] == "FAILED"
    assert "必须为最后一个调用" in result["error"]


def test_未知工具累计两次即终止():
    gateway = FakeGateway(_review_ctx(), [_call(("rm_rf", "{}"), ("drop_table", "{}"))])

    result = agent.start(gateway, _rid())

    assert result["status"] == "FAILED"
    assert "累计错误已达 2 次" in result["error"]
    assert gateway.tools == [], "未知工具不得转发到 Java 网关"


def test_非法JSON参数计为工具错误():
    gateway = FakeGateway(_review_ctx(), [_call(("read_contract_blocks", "{not-json"),
                                                ("read_contract_blocks", "{also-bad"))])

    result = agent.start(gateway, _rid())

    assert result["status"] == "FAILED"
    assert "累计错误已达 2 次" in result["error"]
    assert gateway.tools == []


def test_模型未调用工具即失败():
    gateway = FakeGateway(_review_ctx(),
                          [{"message": {"role": "assistant", "content": "我认为没问题"}}])

    result = agent.start(gateway, _rid())

    assert result["status"] == "FAILED"
    assert "未调用工具" in result["error"]


def test_发送结果不确定时保持暂停():
    gateway = FakeGateway(_review_ctx(),
                          [GatewayError("UNCERTAIN_CALL", "外部调用不确定，需人工核对")])

    result = agent.start(gateway, _rid())

    assert result["status"] == "PENDING"
    assert "外部调用不确定" in result["error"]


def test_问答收尾即完成且无审批节点():
    report = {"business_status": "ANSWERED", "citations": [{"docId": "p0001"}]}
    gateway = FakeGateway(_question_ctx(), [_call(("submit_answer", "{}"))],
                          {"submit_answer": report})

    result = agent.start(gateway, _rid())

    assert result == {"status": "COMPLETED", "report": report}
    assert gateway.tools == [("submit_answer", {})]


def test_问答题业务失败视为任务失败():
    gateway = FakeGateway(_question_ctx(), [_call(("submit_answer", "{}"))],
                          {"submit_answer": {"business_status": "FAILED",
                                             "failure_reason": "证据不足"}})

    result = agent.start(gateway, _rid())

    assert result["status"] == "FAILED"
    assert result["error"] == "证据不足"


def test_模型超时恢复保留轮次且不重放已完成工具():
    rid = _rid()
    report = {"business_status": "NEEDS_INFO", "needed_info": "补充日期"}
    gateway = FakeGateway(_question_ctx(), [
        _call(("search_contract_history", '{"query":"付款"}')),
        GatewayError("UNCERTAIN_CALL", "模型响应待核对"),
        _call(("submit_answer", "{}")),
    ], {"submit_answer": report})

    assert agent.start(gateway, rid)["status"] == "PENDING"
    assert agent.start(gateway, rid) == {"status": "COMPLETED", "report": report}
    assert gateway.steps == [1, 2, 2]
    assert gateway.tools == [("search_contract_history", {"query": "付款"}), ("submit_answer", {})]


def test_已完成运行再次启动直接复用结果():
    rid = _rid()
    report = {"business_status": "NEEDS_INFO"}
    gateway = FakeGateway(_question_ctx(), [_call(("submit_answer", "{}"))],
                          {"submit_answer": report})
    first = agent.start(gateway, rid)
    assert agent.start(gateway, rid) == first
    assert gateway.steps == [1]
    assert gateway.tools == [("submit_answer", {})]


def test_待审批运行再次启动仍等待审批():
    rid = _rid()
    gateway = FakeGateway(_review_ctx(), [_call(("submit_review", "{}"))],
                          {"submit_review": {"business_status": "PASS"}})
    assert agent.start(gateway, rid)["status"] == "INTERRUPTED"
    assert agent.start(gateway, rid)["status"] == "INTERRUPTED"
    assert gateway.steps == [1]
    assert gateway.applied is None
