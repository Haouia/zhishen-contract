"""tools.execute_tool 的单元测试（T1.3）。

覆盖：seen 覆盖累加、规则过滤、未知工具拒绝、submit_review 校验。
"""

import pytest

from contract_agent.tools import execute_tool
from tests._helpers import make_doc, make_valid_review

SAMPLE_TEXTS = [
    "技术服务合同。甲方：示例科技有限公司。乙方：示例软件有限公司。",
    "付款条件：验收合格后 30 日内支付全部款项。",
    "交付范围：详见附件一《需求清单》。",
    "验收标准：双方书面确认验收。",
    "知识产权：本项目成果归甲方所有。",
]


@pytest.fixture
def doc():
    return make_doc(SAMPLE_TEXTS)


def test_read_contract_blocks_accumulates_seen(doc):
    out, seen = execute_tool("read_contract_blocks", {"block_ids": ["p0001"]}, doc, set())
    assert seen == {"p0001"}
    assert [b["id"] for b in out["blocks"]] == ["p0001"]


def test_read_accumulates_across_calls(doc):
    _, seen = execute_tool("read_contract_blocks", {"block_ids": ["p0001", "p0002"]}, doc, {"p0003"})
    assert seen == {"p0001", "p0002", "p0003"}


def test_read_unknown_block_rejected(doc):
    with pytest.raises(ValueError, match="段落 ID 不存在"):
        execute_tool("read_contract_blocks", {"block_ids": ["p9999"]}, doc, set())


def test_search_contract_accumulates_seen(doc):
    out, seen = execute_tool("search_contract", {"query": "付款"}, doc, set())
    assert seen == {"p0002"}
    assert any("付款" in b["text"] for b in out["blocks"])


def test_search_no_match_returns_empty(doc):
    out, seen = execute_tool("search_contract", {"query": "不存在关键词xyz"}, doc, set())
    assert out["blocks"] == []
    assert seen == set()


def test_get_review_rules_filters(doc):
    out, seen = execute_tool("get_review_rules", {"rule_ids": ["PAYMENT"]}, doc, set())
    assert [r["id"] for r in out["rules"]] == ["PAYMENT"]
    assert seen == set()  # 规则读取不改变 seen


def test_submit_review_validates_and_keeps_seen(doc):
    seen = {b.id for b in doc.blocks}
    out, new_seen = execute_tool("submit_review", make_valid_review(doc), doc, seen)
    assert new_seen == seen  # submit 不改变 seen
    assert len(out["findings"]) == 5


def test_submit_review_rejects_invalid(doc):
    seen = {b.id for b in doc.blocks}
    bad = make_valid_review(doc)
    bad["findings"][0]["status"] = "MISSING"
    with pytest.raises(ValueError):
        execute_tool("submit_review", bad, doc, seen)


def test_unknown_tool_rejected(doc):
    with pytest.raises(ValueError, match="未知工具"):
        execute_tool("nonexistent_tool", {}, doc, set())
