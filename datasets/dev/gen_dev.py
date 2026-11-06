"""生成阶段①开发样本：8 份合同 + meta + 替身报告 + bindings + 30 道开发题。

用法（在 contract-review-agent 的 venv 下运行，以复用 python-docx 与 contract_agent）：
    cd contract-review-agent && uv run python ../datasets/dev/gen_dev.py

产物全部落在 datasets/dev/ 下，可重复执行（幂等覆盖）。
"""

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]  # project-01
sys.path.insert(0, str(ROOT / "contract-review-agent"))

from docx import Document as Word  # noqa: E402

from contract_agent.documents import parse_document  # noqa: E402
from contract_agent.schema import validate_review  # noqa: E402

DEV = ROOT / "datasets" / "dev"
CONTRACTS = DEV / "contracts"
OFFLINE = DEV / "offline-reports"
CONTRACTS.mkdir(parents=True, exist_ok=True)
OFFLINE.mkdir(parents=True, exist_ok=True)

PARTY = "示例科技有限公司"

# ---------------------------------------------------------------------------
# 8 份合同样本定义
# ---------------------------------------------------------------------------

CONTRACTS_DATA = [
    {
        "title": "正常合同",
        "scenario": "条款相对完整的正常技术服务合同，仅付款缺逾期责任",
        "known_issues": [{"rule_id": "PAYMENT", "note": "缺少逾期付款责任"}],
        "paragraphs": [
            "技术服务合同。",
            "甲方：示例科技有限公司。乙方：示例软件有限公司。",
            "付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。",
            "交付范围：乙方按附件一《需求清单》交付全部成果。",
            "验收标准：双方以书面形式确认验收结果，验收期限为交付后 15 日。",
            "知识产权：本项目成果的知识产权归甲方所有。",
            "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
            "争议解决：双方协商解决，协商不成的提交有管辖权的人民法院。",
            "本合同自双方签字盖章之日起生效。",
        ],
    },
    {
        "title": "付款风险",
        "scenario": "付款条件由甲方单方满意决定、无明确期限",
        "known_issues": [{"rule_id": "PAYMENT", "note": "单方满意、无明确付款期限"}],
        "paragraphs": [
            "技术服务合同。",
            "甲方：示例科技有限公司。乙方：示例软件有限公司。",
            "付款条件：项目交付后，甲方视成果满意度自行决定付款时间和金额。",
            "交付范围：乙方按附件一《需求清单》交付全部成果。",
            "验收标准：双方以书面形式确认验收结果。",
            "知识产权：本项目成果的知识产权归甲方所有。",
            "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
        ],
    },
    {
        "title": "交付缺失",
        "scenario": "未约定交付范围与成果清单",
        "known_issues": [{"rule_id": "DELIVERY", "note": "交付范围缺失"}],
        "paragraphs": [
            "技术服务合同。",
            "甲方：示例科技有限公司。乙方：示例软件有限公司。",
            "付款条件：验收合格后 30 日内支付全部款项。",
            "验收标准：双方以书面形式确认验收结果。",
            "知识产权：本项目成果的知识产权归甲方所有。",
            "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
        ],
    },
    {
        "title": "验收矛盾",
        "scenario": "验收标准前后矛盾，一段主观、一段客观",
        "known_issues": [{"rule_id": "ACCEPTANCE", "note": "验收标准前后矛盾"}],
        "paragraphs": [
            "技术服务合同。",
            "甲方：示例科技有限公司。乙方：示例软件有限公司。",
            "付款条件：验收合格后 30 日内支付全部款项。",
            "交付范围：乙方按附件一《需求清单》交付全部成果。",
            "验收标准：以甲方最终验收意见为准。",
            "验收标准：验收以双方书面确认为准。",
            "知识产权：本项目成果的知识产权归甲方所有。",
            "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
        ],
    },
    {
        "title": "IP 边界",
        "scenario": "未付款即转移成果，且既有技术一并无条件转让",
        "known_issues": [{"rule_id": "IP", "note": "既有技术一并无条件转让"}],
        "paragraphs": [
            "技术服务合同。",
            "甲方：示例科技有限公司。乙方：示例软件有限公司。",
            "付款条件：验收合格后 30 日内支付全部款项。",
            "交付范围：乙方按附件一《需求清单》交付全部成果。",
            "验收标准：双方以书面形式确认验收结果。",
            "知识产权：本项目成果及乙方既有技术均归甲方所有，甲方无需另行支付。",
            "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。",
        ],
    },
    {
        "title": "责任无限",
        "scenario": "乙方承担无限连带赔偿责任",
        "known_issues": [{"rule_id": "LIABILITY", "note": "无限连带赔偿责任"}],
        "paragraphs": [
            "技术服务合同。",
            "甲方：示例科技有限公司。乙方：示例软件有限公司。",
            "付款条件：验收合格后 30 日内支付全部款项。",
            "交付范围：乙方按附件一《需求清单》交付全部成果。",
            "验收标准：双方以书面形式确认验收结果。",
            "知识产权：本项目成果的知识产权归甲方所有。",
            "责任限制：乙方承担无限连带赔偿责任，包括全部第三方损失。",
        ],
    },
    {
        "title": "多问题",
        "scenario": "付款、交付、验收、IP、责任多项问题叠加",
        "known_issues": [
            {"rule_id": "PAYMENT", "note": "单方满意、无期限"},
            {"rule_id": "DELIVERY", "note": "交付范围缺失"},
            {"rule_id": "ACCEPTANCE", "note": "单方主观验收"},
            {"rule_id": "IP", "note": "既有技术一并转让"},
            {"rule_id": "LIABILITY", "note": "无限赔偿"},
        ],
        "paragraphs": [
            "技术服务合同。",
            "甲方：示例科技有限公司。乙方：示例软件有限公司。",
            "付款条件：项目交付后，甲方视成果满意度自行决定付款时间和金额。",
            "验收标准：以甲方最终验收意见为准。",
            "知识产权：本项目成果及乙方既有技术均归甲方所有。",
            "责任限制：乙方承担无限连带赔偿责任。",
        ],
    },
    {
        "title": "超长段落",
        "scenario": "全部条款挤在一个超长段落中",
        "known_issues": [{"rule_id": "ACCEPTANCE", "note": "验收期限不明确"}],
        "paragraphs": [
            "技术服务合同。甲方：示例科技有限公司。乙方：示例软件有限公司。"
            + "付款条件：乙方完成交付并通过验收后，甲方在 30 日内支付全部款项。"
            + "交付范围：乙方按附件一《需求清单》交付全部成果。"
            + "验收标准：双方以书面形式确认验收结果。"
            + "知识产权：本项目成果的知识产权归甲方所有。"
            + "责任限制：乙方因违约承担的赔偿责任以其已收款项为限。"
            + "争议解决：双方协商解决，协商不成的提交有管辖权的人民法院。",
        ],
    },
]


def make_docx(path: Path, paragraphs: list[str]) -> bytes:
    doc = Word()
    for p in paragraphs:
        doc.add_paragraph(p)
    doc.save(path)
    return path.read_bytes()


def main() -> None:
    metas = []
    bindings = {}

    for i, spec in enumerate(CONTRACTS_DATA, 1):
        name = f"dev-{i:02d}"
        docx_path = CONTRACTS / f"{name}.docx"
        make_docx(docx_path, spec["paragraphs"])

        parsed = parse_document(f"{name}.docx", docx_path.read_bytes())
        meta = {
            "file": f"{name}.docx",
            "title": spec["title"],
            "scenario": spec["scenario"],
            "party": PARTY,
            "sha256": parsed.sha256,
            "block_count": len(parsed.blocks),
            "known_issues": spec["known_issues"],
        }
        metas.append(meta)
        (CONTRACTS / f"{name}.meta.json").write_text(
            json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8"
        )

    # ------------------------------------------------------------------
    # dev-01 离线替身报告（必须逐字通过 validate_review）
    # ------------------------------------------------------------------
    dev01_docx = CONTRACTS / "dev-01.docx"
    doc = parse_document("dev-01.docx", dev01_docx.read_bytes())
    blocks = {b.id: b.text for b in doc.blocks}

    report = {
        "findings": [
            {
                "rule_id": "PAYMENT",
                "status": "RISK",
                "explanation": "付款期限明确，但缺少逾期付款责任。",
                "evidence": [{"block_id": "p0003", "quote": "甲方在 30 日内支付全部款项"}],
            },
            {
                "rule_id": "DELIVERY",
                "status": "NO_ISSUE",
                "explanation": "交付范围明确，引用附件清单。",
                "evidence": [{"block_id": "p0004", "quote": "乙方按附件一《需求清单》交付全部成果"}],
            },
            {
                "rule_id": "ACCEPTANCE",
                "status": "NO_ISSUE",
                "explanation": "验收标准与期限明确。",
                "evidence": [{"block_id": "p0005", "quote": "验收期限为交付后 15 日"}],
            },
            {
                "rule_id": "IP",
                "status": "NO_ISSUE",
                "explanation": "成果权属明确。",
                "evidence": [{"block_id": "p0006", "quote": "本项目成果的知识产权归甲方所有"}],
            },
            {
                "rule_id": "LIABILITY",
                "status": "NO_ISSUE",
                "explanation": "责任限制明确。",
                "evidence": [{"block_id": "p0007", "quote": "以其已收款项为限"}],
            },
        ],
        "revisions": [
            {
                "id": "rev-payment-1",
                "rule_id": "PAYMENT",
                "operation": "replace",
                "block_id": "p0003",
                "original": blocks["p0003"],
                "replacement": blocks["p0003"] + "逾期付款的，甲方按【待确认：逾期利率】支付逾期利息。",
                "reason": "补充逾期付款责任。",
                "source_sha256": doc.sha256,
            }
        ],
    }

    # 逐字校验，确保替身报告合法
    validate_review(report, doc, set(blocks))
    report_path = OFFLINE / "dev-01-report.json"
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    # 服务端绑定输入（阶段② SampleBindingService 读取）
    bindings = {
        "dev-01": {
            "contract_file": "datasets/dev/contracts/dev-01.docx",
            "content_sha256": doc.sha256,
            "report_file": "datasets/dev/offline-reports/dev-01-report.json",
            "note": "离线演示样本：创建 OFFLINE 审查任务时合同版本 content_sha256 必须命中本绑定",
        }
    }
    (DEV / "bindings.json").write_text(
        json.dumps(bindings, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    # 30 道开发题初稿
    questions = [
        {"id": "q001", "type": "review", "question": "这份合同的付款条件存在哪些风险？"},
        {"id": "q002", "type": "review", "question": "交付范围是否明确？请引用原文说明。"},
        {"id": "q003", "type": "review", "question": "验收机制有哪些需要注意的地方？"},
        {"id": "q004", "type": "review", "question": "知识产权的权属约定是否清晰？"},
        {"id": "q005", "type": "review", "question": "责任限制条款是否合理？"},
        {"id": "q006", "type": "review", "question": "这份合同整体存在哪些商业风险？请逐项列出。"},
        {"id": "q007", "type": "review", "question": "付款期限是否明确？"},
        {"id": "q008", "type": "review", "question": "是否存在验收标准前后矛盾的情况？"},
        {"id": "q009", "type": "review", "question": "乙方既有技术的归属是如何约定的？"},
        {"id": "q010", "type": "review", "question": "请总结合同中对乙方不利的条款。"},
        {"id": "q011", "type": "knowledge", "question": "技术开发合同的验收标准一般应如何约定？"},
        {"id": "q012", "type": "knowledge", "question": "逾期付款的违约责任通常包含哪些要素？"},
        {"id": "q013", "type": "knowledge", "question": "知识产权的归属与授权有什么区别？"},
        {"id": "q014", "type": "knowledge", "question": "责任限制条款中赔偿上限的设置要点是什么？"},
        {"id": "q015", "type": "knowledge", "question": "技术服务合同与承揽合同的主要区别？"},
        {"id": "q016", "type": "knowledge", "question": "什么是无限连带责任？"},
        {"id": "q017", "type": "knowledge", "question": "合同中的单方满意条款有什么风险？"},
        {"id": "q018", "type": "knowledge", "question": "交付成果清单缺失会产生什么后果？"},
        {"id": "q019", "type": "knowledge", "question": "知识产权转让与许可使用的边界在哪里？"},
        {"id": "q020", "type": "knowledge", "question": "如何约定付款条件才能降低乙方回款风险？"},
        {"id": "q021", "type": "edge", "question": "这份合同是否约定了解除条件？"},
        {"id": "q022", "type": "edge", "question": "合同中的保密条款具体内容是什么？"},
        {"id": "q023", "type": "edge", "question": "本合同的适用法律是哪个国家的法律？"},
        {"id": "q024", "type": "edge", "question": "乙方需要为哪些第三方责任负责？"},
        {"id": "q025", "type": "edge", "question": "合同的生效日期是哪一天？"},
        {"id": "q026", "type": "review", "question": "对付款条款提出修改建议。"},
        {"id": "q027", "type": "review", "question": "对知识产权条款提出修改建议。"},
        {"id": "q028", "type": "review", "question": "哪些条款存在无限期等待的风险？"},
        {"id": "q029", "type": "knowledge", "question": "合同审查中「待确认」占位符的用途是什么？"},
        {"id": "q030", "type": "edge", "question": "请给出合同中所有涉及金额的数字及其上下文。"},
    ]
    (DEV / "questions.json").write_text(
        json.dumps(questions, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    # 汇总清单
    summary = {
        "generated": [m["file"] for m in metas],
        "party": PARTY,
        "bindings": list(bindings.keys()),
        "offline_report": report_path.relative_to(ROOT).as_posix(),
        "question_count": len(questions),
    }
    # 生成摘要写入 dev_report.json；README.md 为人工维护的说明，不被脚本覆写。
    (DEV / "dev_report.json").write_text(
        json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8",
    )
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
