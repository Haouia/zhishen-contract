# 开发样本（阶段① T1.5）

本目录由 `gen_dev.py` 生成 8 份合同样本及配套数据，供离线演示与回归测试使用。

## 产物

| 文件 | 内容 |
| --- | --- |
| `contracts/` | 8 份 DOCX 合同及同名 `.meta.json`（标题、场景、SHA-256、已知问题） |
| `offline-reports/dev-01-report.json` | 与 dev-01 绑定的离线替身报告（逐字通过 `validate_review`） |
| `bindings.json` | 服务端离线样本绑定（合同文件、内容摘要、报告路径） |
| `questions.json` | 30 道开发题初稿（review / knowledge / edge），含 knowledge 题检索金标 |
| `dev_report.json` | 生成摘要（文件清单、绑定、题目数量） |
| `knowledge-demo.json` | 可导入的知识快照演示夹具（SIMULATED，自编示例指引，非真实法规） |

## 重新生成

在 `contract-review-agent` 的虚拟环境下运行（复用 python-docx 与 contract_agent）：

```bash
cd contract-review-agent
uv run python ../datasets/dev/gen_dev.py
```

脚本可重复执行并覆盖上述产物；`README.md` 为人工维护说明，脚本不会覆写。
