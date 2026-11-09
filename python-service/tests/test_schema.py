"""schema.validate_review 数字占位校验回归测试。

阶段⑥真实模型实验暴露：真实 LLM 会用（1）（2）列表编号组织修订候选，旧校验把个位
列表编号误判为「新增金额/期限」，导致 submit_review 连续两次被拒（工具执行连续失败）。
本测试锁定：列表编号放行、两位数以上金额/期限仍须占位。
"""
from contract_service.schema import Block, Document, validate_review

DOC = Document(
    name="合同", format="text",
    blocks=[
        Block(id="p0001", text="技术服务合同。", source="paste"),
        Block(id="p0002", text="甲方：示例科技有限公司。乙方：示例软件有限公司。", source="paste"),
        Block(id="p0003", text="付款条件：验收合格后 30 日内支付全部款项。", source="paste"),
        Block(id="p0004", text="交付范围：乙方按附件一《需求清单》交付全部成果。", source="paste"),
        Block(id="p0005", text="验收标准：双方以书面形式确认验收结果。", source="paste"),
        Block(id="p0006", text="知识产权：本项目成果的知识产权归甲方所有。", source="paste"),
        Block(id="p0007", text="责任限制：乙方因违约承担的赔偿责任以其已收款项为限。", source="paste"),
    ],
    sha256="af1e7d1e2f35eacdaff3d0fcb1fe3c3df9f1a95dee216495d68831d6740fc3e1",
)

SEEN = {b.id for b in DOC.blocks}


def _review(replacement: str) -> dict:
    return {
        "findings": [
            {"rule_id": "PAYMENT", "status": "RISK", "explanation": "风险",
             "evidence": [{"block_id": "p0003", "quote": "验收合格后 30 日内支付全部款项"}]},
            {"rule_id": "DELIVERY", "status": "RISK", "explanation": "风险",
             "evidence": [{"block_id": "p0004", "quote": "交付范围"}]},
            {"rule_id": "ACCEPTANCE", "status": "UNCERTAIN", "explanation": "不确定", "evidence": []},
            {"rule_id": "IP", "status": "RISK", "explanation": "风险",
             "evidence": [{"block_id": "p0006", "quote": "知识产权归甲方所有"}]},
            {"rule_id": "LIABILITY", "status": "UNCERTAIN", "explanation": "不确定", "evidence": []},
        ],
        "revisions": [{
            "id": "rev1", "rule_id": "PAYMENT", "operation": "replace",
            "block_id": "p0003", "original": DOC.blocks[2].text,
            "replacement": replacement, "reason": "补充", "source_sha256": DOC.sha256,
        }],
    }


def test_列表编号个位数字放行():
    review = validate_review(_review(
        "付款安排为：（1）生效后支付预付款；（2）验收后支付尾款。"), DOC, SEEN)
    assert "（1）" in review.revisions[0].replacement


def test_finding顶层冗余block_id被剥离():
    raw = _review("付款安排不变。")
    # 真实模型偶发在 finding 顶层携带与 evidence 重复的 block_id
    for f in raw["findings"]:
        f["block_id"] = f["evidence"][0]["block_id"] if f.get("evidence") else "p0003"
    review = validate_review(raw, DOC, SEEN)
    assert {f.rule_id for f in review.findings} == {"PAYMENT", "DELIVERY", "ACCEPTANCE", "IP", "LIABILITY"}


def test_两位数字金额须占位():
    import pytest
    with pytest.raises(ValueError, match="待确认"):
        validate_review(_review("付款期限改为 45 日。"), DOC, SEEN)


def test_含小数点金额须占位():
    import pytest
    with pytest.raises(ValueError, match="待确认"):
        validate_review(_review("违约金为 1.5 万元。"), DOC, SEEN)


def test_占位后数字放行():
    review = validate_review(_review("付款期限改为【待确认：45 日】。"), DOC, SEEN)
    assert review.revisions[0].replacement.startswith("付款期限改为【待确认")
