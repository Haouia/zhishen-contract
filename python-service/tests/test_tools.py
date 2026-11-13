"""工具清单一致性测试（M3-1）。

问答工具清单与 Java {@code ToolAllowlist.allowedTools(QUESTION)} 顺序/名称一致；
所有清单内工具 spec 可解析；MCP 补查两工具仅进入问答子集。
"""
from contract_service.tools import (
    ARGUMENTS,
    QUESTION_TOOL_NAMES,
    REVIEW_TOOL_NAMES,
    tool_specs,
)


def test_问答工具清单与Java顺序一致():
    # 与 Java ToolAllowlist.allowedTools(QUESTION) 的固定顺序对齐；
    # read_contract_blocks/search_contract 依赖运行绑定合同版本，问答运行无此绑定，不入选
    expected = ["retrieve_knowledge",
                "search_contract_history", "read_reference", "submit_answer",
                "search_legal_references", "get_legal_reference",
                "search_official_sources", "fetch_official_source"]
    assert QUESTION_TOOL_NAMES == expected


def test_审查工具清单不含MCP补查工具():
    assert "search_legal_references" not in REVIEW_TOOL_NAMES
    assert "get_legal_reference" not in REVIEW_TOOL_NAMES


def test_全部工具spec可解析():
    for names in (REVIEW_TOOL_NAMES, QUESTION_TOOL_NAMES):
        specs = tool_specs(names)
        assert [s["function"]["name"] for s in specs] == names
        for s in specs:
            assert s["function"]["description"]
            assert s["function"]["parameters"]


def test_mcp工具参数schema对齐Java():
    assert "query" in ARGUMENTS["search_legal_references"].model_json_schema()["properties"]
    assert "filters" in ARGUMENTS["search_legal_references"].model_json_schema()["properties"]
    assert "ref_id" in ARGUMENTS["get_legal_reference"].model_json_schema()["properties"]
