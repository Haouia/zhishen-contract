"""store.Store 的单元测试（T1.3）。

覆盖：(run_id, step) 去重、DONE 复用、UNCERTAIN 拒绝重发、预算预留、approve 幂等。
"""

import pytest

from contract_agent.schema import validate_review
from contract_agent.store import Store
from tests._helpers import PARTY, SAMPLE_TEXTS, make_doc, make_valid_review


@pytest.fixture
def store(tmp_path):
    return Store(tmp_path / "ws")


@pytest.fixture
def doc():
    return make_doc(SAMPLE_TEXTS)


def _create_run(store, doc):
    return store.create(doc, b"raw", PARTY, "offline")


# ---------------------------------------------------------------------------
# create 校验
# ---------------------------------------------------------------------------


def test_create_requires_party_in_text(store, doc):
    with pytest.raises(ValueError, match="我方主体名称"):
        store.create(doc, b"raw", "不存在的公司", "offline")


def test_create_rejects_invalid_mode(store, doc):
    with pytest.raises(ValueError, match="运行模式无效"):
        store.create(doc, b"raw", PARTY, "weird")


def test_create_ok(store, doc):
    rid = _create_run(store, doc)
    assert store.run(rid)["status"] == "READY"


# ---------------------------------------------------------------------------
# claim：(run_id, step) 去重 / DONE 复用 / UNCERTAIN 拒绝 / 预算预留
# ---------------------------------------------------------------------------


def test_claim_dedup_by_run_step(store, doc):
    rid = _create_run(store, doc)
    assert store.claim(rid, 0, reserve=0, budget=0) is None
    with pytest.raises(RuntimeError, match="禁止自动重发"):
        store.claim(rid, 0, reserve=0, budget=0)


def test_claim_done_reuse(store, doc):
    rid = _create_run(store, doc)
    store.claim(rid, 1, reserve=0, budget=0)
    store.finish_call(rid, 1, {"message": {"role": "assistant", "content": "ok"}}, 0.1)
    cached = store.claim(rid, 1, reserve=0, budget=0)
    assert cached["message"]["content"] == "ok"


def test_claim_uncertain_rejected(store, doc):
    rid = _create_run(store, doc)
    store.claim(rid, 2, reserve=0, budget=0)
    store.uncertain_call(rid, 2)
    with pytest.raises(RuntimeError, match="发送状态不明"):
        store.claim(rid, 2, reserve=0, budget=0)


def test_budget_reservation_blocks_overspend(store, doc):
    rid = _create_run(store, doc)
    with pytest.raises(ValueError, match="预算不足"):
        store.claim(rid, 0, reserve=100, budget=50)


def test_budget_reservation_allows_within(store, doc):
    rid = _create_run(store, doc)
    assert store.claim(rid, 0, reserve=40, budget=50) is None


# ---------------------------------------------------------------------------
# approve 幂等 / 状态前置
# ---------------------------------------------------------------------------


def test_approve_requires_awaiting(store, doc):
    rid = _create_run(store, doc)
    with pytest.raises(ValueError, match="尚未进入人工确认"):
        store.approve(rid, ["rev1"])


def _to_awaiting(store, rid, doc):
    store.update(rid, "AWAITING_APPROVAL", report=make_valid_review(doc))


def test_approve_generates_new_version(store, doc):
    rid = _create_run(store, doc)
    _to_awaiting(store, rid, doc)
    version = store.approve(rid, ["rev1"])
    assert version == 2  # 原版本 1 + 修订生成 2
    assert store.run(rid)["status"] == "DONE"


def test_approve_idempotent(store, doc):
    rid = _create_run(store, doc)
    _to_awaiting(store, rid, doc)
    v1 = store.approve(rid, ["rev1"])
    v2 = store.approve(rid, ["rev1"])
    assert v1 == v2


def test_approve_rejects_changed_selection(store, doc):
    rid = _create_run(store, doc)
    _to_awaiting(store, rid, doc)
    store.approve(rid, ["rev1"])
    with pytest.raises(ValueError, match="不能改变已完成选择"):
        store.approve(rid, [])


def test_approve_rejects_unknown_candidate(store, doc):
    rid = _create_run(store, doc)
    _to_awaiting(store, rid, doc)
    with pytest.raises(ValueError, match="候选 ID 不存在"):
        store.approve(rid, ["nonexistent"])


# ---------------------------------------------------------------------------
# insert_before 应用顺序（O1）
# ---------------------------------------------------------------------------


def _insert_before_revision(doc):
    return {
        "id": "rev1",
        "rule_id": "PAYMENT",
        "operation": "insert_before",
        "block_id": doc.blocks[0].id,
        "original": doc.blocks[0].text,
        "replacement": "补充：本合同自双方签字之日起生效。",
        "reason": "补充生效条件。",
        "source_sha256": doc.sha256,
    }


def test_validate_review_accepts_insert_before(doc):
    report = make_valid_review(doc)
    report["revisions"] = [_insert_before_revision(doc)]
    result = validate_review(report, doc, {b.id for b in doc.blocks})
    assert result.revisions[0].operation == "insert_before"


def test_approve_applies_insert_before_at_document_start(store, doc):
    report = make_valid_review(doc)
    report["revisions"] = [_insert_before_revision(doc)]
    rid = _create_run(store, doc)
    store.update(rid, "AWAITING_APPROVAL", report=report)
    store.approve(rid, ["rev1"])

    lines = store.version(rid)["content"].split("\n")
    # 插入行在文首，原有块顺序不变
    assert lines == [report["revisions"][0]["replacement"]] + [b.text for b in doc.blocks]


def test_approve_applies_insert_before_and_after_mixed(store, doc):
    report = make_valid_review(doc)
    report["revisions"] = [
        {
            "id": "rev1",
            "rule_id": "PAYMENT",
            "operation": "insert_before",
            "block_id": "p0002",
            "original": doc.blocks[1].text,
            "replacement": "补充：付款前应提供发票。",
            "reason": "补充付款前提。",
            "source_sha256": doc.sha256,
        },
        {
            "id": "rev2",
            "rule_id": "IP",
            "operation": "insert_after",
            "block_id": "p0005",
            "original": doc.blocks[4].text,
            "replacement": "补充：保密义务另行约定。",
            "reason": "补充保密安排。",
            "source_sha256": doc.sha256,
        },
    ]
    rid = _create_run(store, doc)
    store.update(rid, "AWAITING_APPROVAL", report=report)
    store.approve(rid, ["rev1", "rev2"])

    lines = store.version(rid)["content"].split("\n")
    assert lines == [
        doc.blocks[0].text,
        "补充：付款前应提供发票。",
        doc.blocks[1].text,
        doc.blocks[2].text,
        doc.blocks[3].text,
        doc.blocks[4].text,
        "补充：保密义务另行约定。",
    ]
