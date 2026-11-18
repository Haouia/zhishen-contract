"""审查工具元数据（工具执行经 Java 网关）。

本模块只保留工具定义（TOOL_SPECS / DESCRIPTIONS / ARGUMENTS / RULES），供 Agent 把工具清单
传给 Java 的 ``/internal/gateway/model/call``。工具的实际执行（read/search/rules/submit_review）
在 Java 网关 ``/internal/gateway/tools/execute`` 完成（授权 + 计数上限 + 数据访问 + 审计），
Python 侧经 ``gateway_client.tool_execute`` 发起，不本地直连数据。
"""

import json
from pathlib import Path
from typing import Literal

from pydantic import Field

from .schema import Answer, Review, RuleId, Strict

RULES = json.loads(Path(__file__).with_name("rules.json").read_text(encoding="utf-8"))


class ReadArgs(Strict):
    block_ids: list[str] = Field(min_length=1, max_length=1000)


class SearchArgs(Strict):
    query: str = Field(min_length=1, max_length=100)


class RuleArgs(Strict):
    rule_ids: list[RuleId] = Field(min_length=1, max_length=5)


class ReviewSubmission(Review):
    clause_topics: dict[str, str] = Field(default_factory=dict, max_length=1000,
                                         description="在线审查的条款 ID 到法律议题代码的映射")


class RetrieveArgs(Strict):
    query: str = Field(min_length=1, max_length=100)
    top_k: int = Field(default=5, ge=1, le=20)


class ReadReferenceArgs(Strict):
    reference_id: str = Field(min_length=1)
    scope: Literal["kb", "contract"] = "kb"


class SearchLegalRefsArgs(Strict):
    query: str = Field(min_length=1, max_length=100)
    filters: dict | None = None


class GetLegalRefArgs(Strict):
    ref_id: str = Field(min_length=1)


class SearchOfficialArgs(Strict):
    query: str = Field(min_length=1, max_length=100)


class FetchOfficialArgs(Strict):
    url: str = Field(min_length=1, max_length=2000)


ARGUMENTS = {
    "read_contract_blocks": ReadArgs,
    "search_contract": SearchArgs,
    "get_review_rules": RuleArgs,
    "submit_review": ReviewSubmission,
    "retrieve_knowledge": RetrieveArgs,
    "search_contract_history": RetrieveArgs,
    "read_reference": ReadReferenceArgs,
    "submit_answer": Answer,
    "search_legal_references": SearchLegalRefsArgs,
    "get_legal_reference": GetLegalRefArgs,
    "search_official_sources": SearchOfficialArgs,
    "fetch_official_source": FetchOfficialArgs,
}
DESCRIPTIONS = {
    "read_contract_blocks": "读取完整原文段落。输入段落 ID；缺失或无问题判定前必须读取全文。",
    "search_contract": "在当前合同内按字面关键词检索，返回完整段落及来源；无匹配不代表全文缺失。",
    "get_review_rules": "读取固定的技术服务方商业风险清单，不是法律依据。",
    "submit_review": "提交五项审查与修改候选。程序验证结构、引用、全文覆盖和原文摘要。",
    "retrieve_knowledge": "检索已发布参考资料（知识库固定版本），返回命中条文及定位。",
    "search_contract_history": "只检索用户选定的历史合同版本，返回命中段落及定位。",
    "read_reference": "读取检索命中对应的完整条文、资料原文或相邻段落并保留定位。",
    "submit_answer": "提交带引用的问答结果并校验结构、业务状态和引用。ANSWERED 至少一条引用；"
                     "INSUFFICIENT/NEEDS_INFO 保存说明；FAILED 保存失败原因。",
    "search_legal_references": "本地资料不足时按关键词检索公开法规条文摘录（法律 MCP 补查），返回命中及定位。",
    "get_legal_reference": "读取补查命中的单条法规条文全文（法律 MCP 补查）。",
    "search_official_sources": "本地与法律 MCP 均不足时，直接抓取登记官方来源的搜索结果（只访问白名单域名，临时资料待核验）。",
    "fetch_official_source": "抓取登记官方来源的正文并抽取纯文本（只访问白名单域名，临时资料待核验）。",
}

# 按任务类型分授权子集（与 Java ToolAllowlist 顺序一致）。官方网页 2 工具
# （search_official_sources / fetch_official_source）不进入任何子集，由 Java 网关整体禁用。
REVIEW_TOOL_NAMES = ["read_contract_blocks", "search_contract", "get_review_rules",
                     "submit_review", "retrieve_knowledge", "read_reference"]
# 问答运行 agent_run.contract_version_id 为空：read_contract_blocks/search_contract 依赖
# 「运行绑定合同版本」而不可用（真实模型调用会连续失败两次触发终止），故不入问答子集；
# 问答读块/检索经 search_contract_history + read_reference（按选定范围版本解析）。
QUESTION_TOOL_NAMES = ["retrieve_knowledge",
                       "search_contract_history", "read_reference", "submit_answer",
                       "search_legal_references", "get_legal_reference",
                       "search_official_sources", "fetch_official_source"]


def tool_specs(names: list[str]) -> list[dict]:
    return [{"type": "function", "function": {"name": name, "description": DESCRIPTIONS[name],
             "parameters": ARGUMENTS[name].model_json_schema()}} for name in names]


TOOL_SPECS = tool_specs(REVIEW_TOOL_NAMES)
