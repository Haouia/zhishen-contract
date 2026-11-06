import json
from pathlib import Path

from pydantic import Field

from .schema import Document, Review, RuleId, Strict, validate_review

RULES = json.loads(Path(__file__).with_name("rules.json").read_text(encoding="utf-8"))


class ReadArgs(Strict):
    block_ids: list[str] = Field(min_length=1, max_length=1000)


class SearchArgs(Strict):
    query: str = Field(min_length=1, max_length=100)


class RuleArgs(Strict):
    rule_ids: list[RuleId] = Field(min_length=1, max_length=5)


ARGUMENTS = {"read_contract_blocks": ReadArgs, "search_contract": SearchArgs,
             "get_review_rules": RuleArgs, "submit_review": Review}
DESCRIPTIONS = {
    "read_contract_blocks": "读取完整原文段落。输入段落 ID；缺失或无问题判定前必须读取全文。",
    "search_contract": "在当前合同内按字面关键词检索，返回完整段落及来源；无匹配不代表全文缺失。",
    "get_review_rules": "读取固定的技术服务方商业风险清单，不是法律依据。",
    "submit_review": "提交五项审查与修改候选。程序验证结构、引用、全文覆盖和原文摘要。",
}
TOOL_SPECS = [{"type": "function", "function": {"name": name, "description": DESCRIPTIONS[name],
                "parameters": args.model_json_schema()}} for name, args in ARGUMENTS.items()]


def execute_tool(name: str, raw: dict, doc: Document, seen: set[str]):
    if name not in ARGUMENTS:
        raise ValueError("未知工具")
    args = ARGUMENTS[name].model_validate(raw)
    blocks = {b.id: b for b in doc.blocks}
    if name == "get_review_rules":
        return {**RULES, "rules": [r for r in RULES["rules"] if r["id"] in args.rule_ids]}, seen
    if name == "submit_review":
        return validate_review(raw, doc, seen).model_dump(), seen
    if name == "read_contract_blocks":
        if not set(args.block_ids) <= blocks.keys():
            raise ValueError("段落 ID 不存在")
        selected = [blocks[i] for i in dict.fromkeys(args.block_ids)]
    else:
        selected = [b for b in doc.blocks if args.query.casefold() in b.text.casefold()][:30]
    return {"blocks": [b.model_dump() for b in selected]}, seen | {b.id for b in selected}
