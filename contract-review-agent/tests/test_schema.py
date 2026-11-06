"""schema.validate_review 校验核心的单元测试（T1.3）。

覆盖：五项各一次、全文覆盖前置、子串证据、待确认占位、sha256 绑定。
"""

import copy

import pytest

from contract_agent.schema import validate_review
from tests._helpers import SAMPLE_TEXTS, make_doc, make_valid_review


@pytest.fixture
def doc():
    return make_doc(SAMPLE_TEXTS)


@pytest.fixture
def seen(doc):
    return {b.id for b in doc.blocks}


def test_valid_review_passes(doc, seen):
    review = validate_review(make_valid_review(doc), doc, seen)
    assert {f.rule_id for f in review.findings} == {"PAYMENT", "DELIVERY", "ACCEPTANCE", "IP", "LIABILITY"}


def test_fewer_than_five_findings_rejected(doc, seen):
    raw = make_valid_review(doc)
    raw["findings"] = raw["findings"][:4]
    with pytest.raises(ValueError):
        validate_review(raw, doc, seen)


def test_duplicate_rule_id_rejected(doc, seen):
    raw = make_valid_review(doc)
    raw["findings"][1]["rule_id"] = "PAYMENT"  # 重复 PAYMENT
    with pytest.raises(ValueError, match="五项检查必须各出现一次"):
        validate_review(raw, doc, seen)


def test_missing_requires_full_coverage(doc):
    raw = make_valid_review(doc)
    partial = {"p0001", "p0002"}  # 未读全文
    with pytest.raises(ValueError, match="必须读取全文"):
        validate_review(raw, doc, partial)


def test_no_issue_requires_full_coverage(doc):
    raw = make_valid_review(doc)
    partial = {b.id for b in doc.blocks} - {"p0003"}
    with pytest.raises(ValueError, match="必须读取全文"):
        validate_review(raw, doc, partial)


def test_risk_requires_evidence(doc, seen):
    raw = make_valid_review(doc)
    raw["findings"][0]["evidence"] = []  # PAYMENT=RISK 去掉证据
    with pytest.raises(ValueError, match="必须提供原文证据"):
        validate_review(raw, doc, seen)


def test_no_issue_requires_evidence(doc, seen):
    raw = make_valid_review(doc)
    raw["findings"][1]["evidence"] = []  # DELIVERY=NO_ISSUE 去掉证据
    with pytest.raises(ValueError, match="必须提供原文证据"):
        validate_review(raw, doc, seen)


def test_missing_rejects_evidence(doc, seen):
    raw = make_valid_review(doc)
    raw["findings"][2]["evidence"] = [{"block_id": "p0004", "quote": "验收标准"}]
    with pytest.raises(ValueError, match="缺失条款不得伪造引用"):
        validate_review(raw, doc, seen)


def test_evidence_quote_must_be_substring(doc, seen):
    raw = make_valid_review(doc)
    raw["findings"][0]["evidence"][0]["quote"] = "不存在的句子"
    with pytest.raises(ValueError, match="真实子串"):
        validate_review(raw, doc, seen)


def test_evidence_block_must_be_seen(doc, seen):
    raw = make_valid_review(doc)
    # block 存在于文档但未在 seen 中
    raw["findings"][0]["evidence"][0]["block_id"] = "p0003"
    seen_without = seen - {"p0003"}
    with pytest.raises(ValueError, match="已读取段落"):
        validate_review(raw, doc, seen_without)


def test_revision_sha256_binding(doc, seen):
    raw = make_valid_review(doc)
    raw["revisions"][0]["source_sha256"] = "0" * 64
    with pytest.raises(ValueError, match="绑定当前原文"):
        validate_review(raw, doc, seen)


def test_revision_original_must_match_block(doc, seen):
    raw = make_valid_review(doc)
    raw["revisions"][0]["original"] = "被篡改的原文"
    with pytest.raises(ValueError, match="原文与目标段落不一致"):
        validate_review(raw, doc, seen)


def test_revision_block_must_be_seen(doc):
    # 构造不含 MISSING/NO_ISSUE 的报告，避免全文覆盖检查先触发，聚焦 revision 的 block 归属
    raw = {
        "findings": [
            {"rule_id": "PAYMENT", "status": "RISK", "explanation": "风险",
             "evidence": [{"block_id": "p0002", "quote": "验收合格后 30 日内支付全部款项"}]},
            {"rule_id": "DELIVERY", "status": "RISK", "explanation": "风险",
             "evidence": [{"block_id": "p0003", "quote": "交付范围"}]},
            {"rule_id": "ACCEPTANCE", "status": "UNCERTAIN", "explanation": "不确定", "evidence": []},
            {"rule_id": "IP", "status": "RISK", "explanation": "风险",
             "evidence": [{"block_id": "p0005", "quote": "本项目成果归甲方所有"}]},
            {"rule_id": "LIABILITY", "status": "UNCERTAIN", "explanation": "不确定", "evidence": []},
        ],
        "revisions": [{
            "id": "rev1", "rule_id": "PAYMENT", "operation": "replace",
            "block_id": "p0004",  # 未在 seen 中
            "original": doc.blocks[3].text,
            "replacement": "验收标准：双方书面确认验收，逾期【待确认：期限】。",
            "reason": "补充", "source_sha256": doc.sha256,
        }],
    }
    seen = {"p0001", "p0002", "p0003", "p0005"}  # 不含 p0004
    with pytest.raises(ValueError, match="已读取段落"):
        validate_review(raw, doc, seen)


def test_revision_on_no_issue_rule_rejected(doc, seen):
    raw = make_valid_review(doc)
    raw["revisions"][0]["rule_id"] = "DELIVERY"  # DELIVERY=NO_ISSUE 不应有修改
    with pytest.raises(ValueError, match="未发现问题的检查项不应生成修改"):
        validate_review(raw, doc, seen)


def test_new_number_requires_placeholder(doc, seen):
    raw = make_valid_review(doc)
    raw["revisions"][0]["replacement"] = "付款期限改为 45 日。"  # 45 不在原文
    with pytest.raises(ValueError, match="待确认"):
        validate_review(raw, doc, seen)


def test_placeholder_number_allowed(doc, seen):
    raw = make_valid_review(doc)
    raw["revisions"][0]["replacement"] = "付款期限改为【待确认：45 日】。"
    review = validate_review(raw, doc, seen)
    assert review.revisions[0].replacement.startswith("付款期限改为【待确认")


def test_duplicate_revision_id_rejected(doc, seen):
    raw = make_valid_review(doc)
    dup = copy.deepcopy(raw["revisions"][0])
    dup["id"] = raw["revisions"][0]["id"]  # 同 id
    dup["block_id"] = "p0004"
    dup["original"] = doc.blocks[3].text
    dup["rule_id"] = "ACCEPTANCE"
    raw["revisions"].append(dup)
    with pytest.raises(ValueError, match="ID 重复"):
        validate_review(raw, doc, seen)
