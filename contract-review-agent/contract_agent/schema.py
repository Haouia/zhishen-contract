import hashlib
import json
import re
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

RULE_IDS = ("PAYMENT", "DELIVERY", "ACCEPTANCE", "IP", "LIABILITY")
RuleId = Literal["PAYMENT", "DELIVERY", "ACCEPTANCE", "IP", "LIABILITY"]
Status = Literal["RISK", "MISSING", "NO_ISSUE", "UNCERTAIN"]


def digest(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def canonical(value) -> str:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


class Strict(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class Block(Strict):
    id: str
    text: str = Field(min_length=1, max_length=20000)
    source: str
    page: int | None = Field(default=None, ge=1)


class Document(Strict):
    name: str
    format: Literal["text", "docx", "pdf"]
    blocks: list[Block] = Field(min_length=1, max_length=1000)
    sha256: str
    warnings: list[str] = Field(default_factory=list)

    def text(self) -> str:
        return "\n".join(b.text for b in self.blocks)


class Evidence(Strict):
    block_id: str
    quote: str = Field(min_length=1, max_length=2000)


class Finding(Strict):
    rule_id: RuleId
    status: Status
    explanation: str = Field(min_length=1, max_length=1500)
    evidence: list[Evidence] = Field(max_length=12)


class Revision(Strict):
    id: str = Field(pattern=r"^[a-zA-Z0-9_-]{1,40}$")
    rule_id: RuleId
    operation: Literal["replace", "insert_before", "insert_after"]
    block_id: str
    original: str = Field(max_length=20000)
    replacement: str = Field(min_length=1, max_length=4000)
    reason: str = Field(min_length=1, max_length=1000)
    source_sha256: str


class Review(Strict):
    findings: list[Finding] = Field(min_length=5, max_length=5)
    revisions: list[Revision] = Field(max_length=10)


def validate_review(raw, doc: Document, seen: set[str]) -> Review:
    result = Review.model_validate(raw)
    if {f.rule_id for f in result.findings} != set(RULE_IDS):
        raise ValueError("五项检查必须各出现一次")
    blocks = {b.id: b.text for b in doc.blocks}
    for f in result.findings:
        if f.status in {"MISSING", "NO_ISSUE"} and seen != set(blocks):
            raise ValueError("判定缺失或未发现问题前必须读取全文")
        if f.status in {"RISK", "NO_ISSUE"} and not f.evidence:
            raise ValueError("风险或未发现问题必须提供原文证据")
        if f.status == "MISSING" and f.evidence:
            raise ValueError("缺失条款不得伪造引用")
        for e in f.evidence:
            if e.block_id not in seen or e.quote not in blocks.get(e.block_id, ""):
                raise ValueError("引用必须来自已读取段落的真实子串")
    if len({r.id for r in result.revisions}) != len(result.revisions):
        raise ValueError("修改候选 ID 重复")
    statuses = {f.rule_id: f.status for f in result.findings}
    for r in result.revisions:
        if r.source_sha256 != doc.sha256 or r.block_id not in seen:
            raise ValueError("修改必须绑定当前原文及已读取段落")
        if r.original != blocks.get(r.block_id):
            raise ValueError("修改的原文与目标段落不一致")
        if statuses[r.rule_id] == "NO_ISSUE":
            raise ValueError("未发现问题的检查项不应生成修改")
        # Numbers in existing facts may be retained; new terms require an explicit placeholder.
        numbers = set(re.findall(r"\d+(?:[.,]\d+)*", doc.text()))
        proposed = re.sub(r"【待确认[^】]*】", "", r.replacement)
        if set(re.findall(r"\d+(?:[.,]\d+)*", proposed)) - numbers:
            raise ValueError("新增金额或期限请使用【待确认：具体内容】占位")
    return result
