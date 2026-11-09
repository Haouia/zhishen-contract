# DeepSeek + 北大法宝 MCP 补查评测（deepseek-mcp-eval-v1）

> 阶段⑥ M5-3「三方案对比」之**真实模型 + 真实 MCP 臂**。对审查五维度的法律主题直查北大法宝
> `search_law_articles`，衡量补查召回（是否命中相关现行有效法规，供审查 RISK 项补法源引用）。
> 复算脚本：`eval/mcp_supplement_eval.py`；原始数据：`datasets/eval/mcp-supplement-v1.json`。

## 1. 说明

- MCP 补查**不改变**五项判断（RISK / NO_ISSUE），只对 RISK 项补法规引用。因此本臂与
  `docs/deepseek-eval-v1.md` 的准确率（33.3%）**不直接相加**，单列补查召回。
- 与审查流程的关系：审查工具清单（`REVIEW_TOOL_NAMES`）不含 MCP 工具；`search_legal_references` /
  `get_legal_reference` 属问答/补查子集（本地知识不足时触发）。本臂按「审查维度 → 法律主题」映射
  直查真实 MCP，验证补查对审查结论的可引用性。

## 2. 结果

| 维度 | 法律主题查询 | 命中 | 首条（现行有效） |
|---|---|---|---|
| PAYMENT | 合同付款义务 逾期付款 违约责任 | 10 | 律师办理买卖合同法律事务操作指引 · 第二百二十六条 |
| DELIVERY | 合同履行 交付标的物 履行期限 | 5 | 中华人民共和国民法典 · 第六百零一条 |
| ACCEPTANCE | 合同验收 质量异议 检验期间 | 10 | 中华人民共和国民法典 · 第六百二十二条 |
| IP | 技术开发合同 知识产权归属 技术成果 | 9 | 最高法·技术合同纠纷案件若干问题纪要 · 第一条 |
| LIABILITY | 违约责任 赔偿范围 违约金 | 10 | 最高法·贯彻实施民法典工作会议纪要 · 第十一条 |
| **合计** | | **44** | 5/5 维度命中，全部「现行有效」 |

## 3. 结论

1. **5/5 维度命中相关现行有效法规**，首条均为民法典/最高法司法解释级法源，与审查维度语义对应
   （DELIVERY→民法典履行期限、ACCEPTANCE→质量异议、IP→技术合同纠纷纪要、LIABILITY→违约赔偿纪要）。
2. MCP 补查对审查的增值在于**为 RISK 项提供可引用法源**，而非改变判断；实际产品中可在
   `AWAITING_APPROVAL` 人工确认环节按需触发，落 `legal_reference` / `supplement_attempt` 审计。
3. 真实 MCP 依赖 `MSYS_NO_PATHCONV=1`（Git Bash 路径转换坑，已固化 `scripts/dev-up.sh`），
   响应解析取 `structuredContent.result[]`（`law_title/article_label/timeliness/article_content`）。
