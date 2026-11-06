"""测试共享的可复用构造函数（非 fixture，供各测试模块直接 import）。"""

from contract_agent.schema import Block, Document, digest

SAMPLE_TEXTS = [
    "技术服务合同。甲方：示例科技有限公司。乙方：示例软件有限公司。",
    "付款条件：验收合格后 30 日内支付全部款项。",
    "交付范围：详见附件一《需求清单》。",
    "验收标准：双方书面确认验收。",
    "知识产权：本项目成果归甲方所有。",
]

PARTY = "示例科技有限公司"


def make_doc(texts: list[str], name: str = "sample.txt") -> Document:
    blocks = [
        Block(id=f"p{i:04d}", text=t, source=f"文本第 {i} 行", page=None)
        for i, t in enumerate(texts, 1)
    ]
    return Document(
        name=name,
        format="text",
        blocks=blocks,
        sha256=digest("\n".join(texts)),
        warnings=[],
    )


def make_valid_review(doc: Document) -> dict:
    """构造一个通过 validate_review 的合法报告（seen 需为全部块）。"""
    return {
        "findings": [
            {
                "rule_id": "PAYMENT",
                "status": "RISK",
                "explanation": "付款存在风险。",
                "evidence": [{"block_id": "p0002", "quote": "验收合格后 30 日内支付全部款项"}],
            },
            {
                "rule_id": "DELIVERY",
                "status": "NO_ISSUE",
                "explanation": "交付范围已约定。",
                "evidence": [{"block_id": "p0003", "quote": "交付范围：详见附件一"}],
            },
            {
                "rule_id": "ACCEPTANCE",
                "status": "MISSING",
                "explanation": "缺少明确验收期限。",
                "evidence": [],
            },
            {
                "rule_id": "IP",
                "status": "RISK",
                "explanation": "权属约定需关注。",
                "evidence": [{"block_id": "p0005", "quote": "本项目成果归甲方所有"}],
            },
            {
                "rule_id": "LIABILITY",
                "status": "UNCERTAIN",
                "explanation": "责任限制不明。",
                "evidence": [],
            },
        ],
        "revisions": [
            {
                "id": "rev1",
                "rule_id": "PAYMENT",
                "operation": "replace",
                "block_id": "p0002",
                "original": doc.blocks[1].text,
                "replacement": "付款条件：验收合格后 30 日内支付全部款项，逾期按【待确认：利率】计息。",
                "reason": "补充逾期责任。",
                "source_sha256": doc.sha256,
            }
        ],
    }
