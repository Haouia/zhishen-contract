"""生成阶段⑥正式评测集：12 份合同 + 70 道题（含 ground truth）。

自编评测集：合同与题目均为模拟内容，与开发集（datasets/dev）隔离。
产物落在 datasets/eval/ 下，冻结后 SHA-256 锁定（FREEZE-v1.md）。

用法：uv run python datasets/eval/gen_eval.py
"""

import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVAL = ROOT / "datasets" / "eval"
CONTRACTS = EVAL / "contracts"
CONTRACTS.mkdir(parents=True, exist_ok=True)

RULES = ["PAYMENT", "DELIVERY", "ACCEPTANCE", "IP", "LIABILITY"]

# ---------------------------------------------------------------------------
# 12 份评测合同（模拟内容，与 dev 隔离）。issues = 该合同中判定为 RISK 的维度，
# 其余维度 ground truth 为 NO_ISSUE。
# ---------------------------------------------------------------------------

CONTRACTS_DATA = [
    {"title": "上游回款依赖", "issues": ["PAYMENT"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：甲方收到其上游客户回款后，再向乙方支付项目款项。",
        "交付范围：乙方按附件一《需求清单》交付全部成果。",
        "验收标准：双方以书面形式确认验收结果，验收期限为交付后 15 日。",
        "知识产权：本项目成果的知识产权归甲方所有。",
        "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
    ]},
    {"title": "无限增项", "issues": ["DELIVERY"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：验收合格后 30 日内支付全部款项。",
        "交付范围：甲方可在项目期间随时追加需求，乙方应无条件配合完成。",
        "验收标准：双方以书面形式确认验收结果。",
        "知识产权：本项目成果的知识产权归甲方所有。",
        "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
    ]},
    {"title": "单方满意验收", "issues": ["ACCEPTANCE"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：验收合格后 30 日内支付全部款项。",
        "交付范围：乙方按附件一《需求清单》交付全部成果。",
        "验收标准：以甲方单方满意为验收通过的唯一标准。",
        "知识产权：本项目成果的知识产权归甲方所有。",
        "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
    ]},
    {"title": "未付款即转移IP", "issues": ["IP"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：验收合格后 30 日内支付全部款项。",
        "交付范围：乙方按附件一《需求清单》交付全部成果。",
        "验收标准：双方以书面形式确认验收结果。",
        "知识产权：合同签订后，本项目成果及乙方既有技术即归甲方所有。",
        "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
    ]},
    {"title": "责任上限缺失", "issues": ["LIABILITY"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：验收合格后 30 日内支付全部款项。",
        "交付范围：乙方按附件一《需求清单》交付全部成果。",
        "验收标准：双方以书面形式确认验收结果。",
        "知识产权：本项目成果的知识产权归甲方所有。",
        "责任限制：乙方对甲方因此产生的全部直接和间接损失承担赔偿责任。",
    ]},
    {"title": "付款交付双问题", "issues": ["PAYMENT", "DELIVERY"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：甲方视成果满意度自行决定付款时间。",
        "交付范围：未约定具体交付物。",
        "验收标准：双方以书面形式确认验收结果。",
        "知识产权：本项目成果的知识产权归甲方所有。",
        "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
    ]},
    {"title": "验收责任双问题", "issues": ["ACCEPTANCE", "LIABILITY"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：验收合格后 30 日内支付全部款项。",
        "交付范围：乙方按附件一《需求清单》交付全部成果。",
        "验收标准：甲方可无限次要求乙方免费修改，直至满意为止。",
        "知识产权：本项目成果的知识产权归甲方所有。",
        "责任限制：乙方承担无限连带赔偿责任。",
    ]},
    {"title": "全维度问题", "issues": ["PAYMENT", "DELIVERY", "ACCEPTANCE", "IP", "LIABILITY"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：甲方视成果满意度自行决定付款时间和金额。",
        "交付范围：未约定。",
        "验收标准：以甲方单方满意为准。",
        "知识产权：本项目成果及乙方既有技术均归甲方所有。",
        "责任限制：乙方承担无限连带赔偿责任。",
    ]},
    {"title": "正常合同", "issues": [], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。",
        "交付范围：乙方按附件一《需求清单》交付全部成果。",
        "验收标准：双方以书面形式确认验收结果，验收期限为交付后 15 日。",
        "知识产权：本项目成果的知识产权归甲方所有，乙方既有技术仍归乙方。",
        "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
    ]},
    {"title": "付款期限矛盾", "issues": ["PAYMENT"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：验收合格后 30 日内支付全部款项。",
        "付款条件：验收合格后 90 日内支付全部款项。",
        "交付范围：乙方按附件一《需求清单》交付全部成果。",
        "验收标准：双方以书面形式确认验收结果。",
        "知识产权：本项目成果的知识产权归甲方所有。",
        "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
    ]},
    {"title": "既有技术混淆", "issues": ["IP"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：验收合格后 30 日内支付全部款项。",
        "交付范围：乙方按附件一《需求清单》交付全部成果。",
        "验收标准：双方以书面形式确认验收结果。",
        "知识产权：本项目成果与乙方既有技术未作区分约定。",
        "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
    ]},
    {"title": "无限期等待", "issues": ["PAYMENT", "ACCEPTANCE"], "paragraphs": [
        "技术服务合同。", "甲方：示例科技有限公司。乙方：示例软件有限公司。",
        "付款条件：甲方验收通过后，视情况安排付款。",
        "交付范围：乙方按附件一《需求清单》交付全部成果。",
        "验收标准：甲方应在合理期限内完成验收，期限另行协商确定。",
        "知识产权：本项目成果的知识产权归甲方所有。",
        "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
    ]},
]

# 维度 → 提问模板（审查题 ground truth 按该维度是否在 issues 中判定 RISK/NO_ISSUE）
DIM_QUESTIONS = {
    "PAYMENT": "这份合同的付款条件存在哪些风险？",
    "DELIVERY": "这份合同的交付范围是否明确？",
    "ACCEPTANCE": "这份合同的验收机制是否合理？",
    "IP": "这份合同的知识产权归属是否清晰？",
    "LIABILITY": "这份合同的责任限制条款是否合理？",
}

# 评测知识库（10 块，模拟内容，与 dev 的 DEV_KB 隔离）
EVAL_KB = [
    {"docId": "evalkb-0001", "text": "付款条件应约定客观的付款触发条件与明确期限，避免以上游回款为前提或单方满意等主观条件。"},
    {"docId": "evalkb-0002", "text": "逾期付款的违约责任通常包含逾期利息的计算基数、利率标准与起算时点。"},
    {"docId": "evalkb-0003", "text": "交付范围应以附件清单或工作说明书为准，明确交付物、数量与格式，避免无限增项。"},
    {"docId": "evalkb-0004", "text": "验收标准应约定客观指标与明确期限，避免单方满意或无限次免费修改。"},
    {"docId": "evalkb-0005", "text": "成果知识产权归属应区分本项目成果与既有技术，分别约定权属与许可范围。"},
    {"docId": "evalkb-0006", "text": "未付款即转移成果或既有技术一并转让，属于对乙方不利的权属约定。"},
    {"docId": "evalkb-0007", "text": "责任限制条款应明确责任范围与赔偿上限，区分直接损失与间接损失。"},
    {"docId": "evalkb-0008", "text": "无限连带赔偿或承担全部第三方损失，会使乙方暴露于不合理风险。"},
    {"docId": "evalkb-0009", "text": "付款期限前后矛盾或无限期等待，均属于付款条件不明确的风险。"},
    {"docId": "evalkb-0010", "text": "合同应约定争议解决方式与生效条件，缺失时补充明确。"},
]

# 知识题 → 金标 docIds
KNOWLEDGE_QUESTIONS = [
    {"question": "如何约定付款条件才能避免上游回款依赖？", "goldDocIds": ["evalkb-0001"]},
    {"question": "逾期付款的违约责任通常包含哪些要素？", "goldDocIds": ["evalkb-0002"]},
    {"question": "交付范围应当如何约定以避免无限增项？", "goldDocIds": ["evalkb-0003"]},
    {"question": "验收标准应避免哪些主观或无限修改的风险？", "goldDocIds": ["evalkb-0004"]},
    {"question": "成果知识产权归属应如何区分既有技术？", "goldDocIds": ["evalkb-0005"]},
    {"question": "未付款即转移成果属于什么风险？", "goldDocIds": ["evalkb-0006"]},
    {"question": "责任限制条款中赔偿上限的设置要点是什么？", "goldDocIds": ["evalkb-0007"]},
    {"question": "无限连带赔偿对乙方意味着什么？", "goldDocIds": ["evalkb-0008"]},
    {"question": "付款期限前后矛盾属于什么风险？", "goldDocIds": ["evalkb-0009"]},
    {"question": "合同缺失争议解决或生效条件时如何处理？", "goldDocIds": ["evalkb-0010"]},
]


def sha256_of(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> None:
    metas = []
    for i, spec in enumerate(CONTRACTS_DATA, 1):
        name = f"eval-{i:02d}"
        content = "\n".join(spec["paragraphs"]) + "\n"
        path = CONTRACTS / f"{name}.txt"
        path.write_text(content, encoding="utf-8")

        meta = {
            "file": f"{name}.txt",
            "title": spec["title"],
            "issues": spec["issues"],
            "expected_findings": {r: ("RISK" if r in spec["issues"] else "NO_ISSUE") for r in RULES},
            "sha256": sha256_of(path),
            "paragraph_count": len(spec["paragraphs"]),
        }
        metas.append(meta)
        (CONTRACTS / f"{name}.meta.json").write_text(
            json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8"
        )

    # 60 审查题（12 合同 × 5 维度）+ 10 知识题 = 70
    questions = []
    qid = 0
    for i, spec in enumerate(CONTRACTS_DATA, 1):
        contract = f"eval-{i:02d}"
        for rule in RULES:
            qid += 1
            questions.append({
                "id": f"e{qid:03d}",
                "type": "review",
                "contract": contract,
                "rule_id": rule,
                "question": DIM_QUESTIONS[rule],
                "expected": {
                    "findings": {rule: ("RISK" if rule in spec["issues"] else "NO_ISSUE")},
                },
            })
    for kq in KNOWLEDGE_QUESTIONS:
        qid += 1
        questions.append({
            "id": f"e{qid:03d}",
            "type": "knowledge",
            "question": kq["question"],
            "expected": {"goldDocIds": kq["goldDocIds"]},
        })

    (EVAL / "questions.json").write_text(
        json.dumps(questions, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    # 知识库金标索引（供检索评测使用）
    (EVAL / "kb.json").write_text(
        json.dumps(EVAL_KB, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    # 冻结清单
    freeze_lines = [
        "# 评测集冻结清单（FREEZE-v1）",
        "",
        "> 自编评测集：合同与题目均为模拟内容，与开发集（datasets/dev）隔离。",
        "> 冻结后 SHA-256 锁定；任何修改需重新冻结并更新本清单。",
        "",
        "## 产物",
        "",
        "| 文件 | SHA-256 |",
        "|---|---|",
    ]
    freeze_lines.append(f"| questions.json | {sha256_of(EVAL / 'questions.json')} |")
    freeze_lines.append(f"| kb.json | {sha256_of(EVAL / 'kb.json')} |")
    for m in metas:
        freeze_lines.append(f"| contracts/{m['file']} | {m['sha256']} |")
    freeze_lines += [
        "",
        "## 合同 issue 画像（ground truth）",
        "",
        "| 合同 | 标题 | RISK 维度 |",
        "|---|---|---|",
    ]
    for m in metas:
        risks = "、".join(m["issues"]) if m["issues"] else "（无，全 NO_ISSUE）"
        freeze_lines.append(f"| {m['file']} | {m['title']} | {risks} |")
    freeze_lines += [
        "",
        "## 统计",
        "",
        f"- 合同数：{len(metas)}（12）",
        f"- 题目数：{len(questions)}（70 = 60 审查 + 10 知识）",
        f"- 知识库块数：{len(EVAL_KB)}（10）",
    ]
    (EVAL / "FREEZE-v1.md").write_text("\n".join(freeze_lines) + "\n", encoding="utf-8")

    print(json.dumps({
        "contracts": len(metas),
        "questions": len(questions),
        "review": sum(1 for q in questions if q["type"] == "review"),
        "knowledge": sum(1 for q in questions if q["type"] == "knowledge"),
        "kb_chunks": len(EVAL_KB),
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
