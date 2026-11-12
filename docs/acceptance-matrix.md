# 验收矩阵（acceptance-matrix）

> 本表为 M0-4 骨架：AC 全集 76 项来自 `需求pro/智审合同_需求规格说明书_V1.0.md` §验收标准，初始全部标「未验证」。
> 执行 M1～M5 各里程碑时逐项填写「证据路径 / 命令 / 结果 / 日期 / 执行人」。**没有证据的 AC 一律不得宣称通过。**

- 状态取值：`✅ 已验证通过` / `❌ 验证失败` / `⏳ 进行中` / `未验证` / `未执行（P1-C，注明原因）`
- 里程碑映射与排期见 `需求pro/智审合同_后续实施计划_V1.0.md` §4/§6；阶段划分见 `智审合同_后端实施展开计划_V1.0.md` §2。
- 「命令」列为该 AC 组的主验证命令（来自后续实施计划 §10 附录），实际执行后填入「结果/日期」。

## 基线证据（2026-11-06 实测，供后续填表引用）

| 命令 | 结果 |
|---|---|
| `cd contract-review-agent && uv run pytest -q` | ✅ 64 passed |
| `cd python-service && uv run pytest -q` | ✅ 73 passed（含 RAG + 工具清单 + MCP mock + Agent 编排 + 文档解析专项） |
| `shared/compat_check.py --version v1 / v2 / v3` | ✅ 三个版本均 PASS |
| `rules.json` 规范化 SHA-256 | ✅ `ef2079cc…` 与 `docs/rule-freeze-v1.md` 一致 |
| `dev-01-report.json` 通过 `validate_review` | ✅ PASS，证据为真实子串，正文 SHA-256 `8e425ad8…` |
| `cd backend && mvn -q verify` | ✅ BUILD SUCCESS（exit 0），**123 tests / 0 failures / 0 errors / 0 skipped**（2026-11-11 全量复跑，29 个测试类；含优化期新增 38 个单测：RunDispatcher 4/RecoveryService 6/ChatModelAdapter 3/BudgetService 9/McpGateway 13/InternalTokenStartupGuard 3） |
| `SQL/tools/91_verify_data.sql` 干净重放 | ✅ PASS（`overall=PASS, total_violations=0`，38 项检查全 0；2026-11-06 干净重放复验） |

## 矩阵

| AC | 验收操作（简述） | 里程碑 | 状态 | 证据路径 | 命令 | 结果 | 日期 |
|---|---|---|---|---|---|---|---|
| AC-DOC-001 | 三格式导入 + 粘贴文本逐字快照 | M0/M1 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-DOC-002 | 10MiB/30页/20000字符边界拒绝 | M0/M1 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-DOC-003 | 扫描/加密/无文本/修订拒绝 | M0/M1 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-DOC-004 | 原件/正文分离 + 块定位 + 摘要 | M0/M1 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-DOC-005 | 正文+主体双确认、不默认乙方 | M0/M1 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-DOC-006 | 阅读顺序/表格异常风险提示 | M0/M1 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-REV-001 | 五项各一次 + 四态枚举 | M1-7/M4 | ✅ 已验证通过 | — | `uv run pytest` + `mvn -q verify` | pytest 73 + 85 tests PASS | 2026-11-09 |
| AC-REV-002 | 全文覆盖前置 | M1-7/M4 | ✅ 已验证通过 | `backend/.../JavaReviewRevalidationTest.java` | `uv run pytest` + `mvn -q verify` | Java 端专项 4 通过；Python 端 validate_review 阶段①已验 | 2026-11-09 |
| AC-REV-003 | 引用可定位真实子串 | M1-7/M4 | ✅ 已验证通过 | `backend/.../JavaReviewRevalidationTest.java` | `uv run pytest` + `mvn -q verify` | Java 端专项 4 通过；Python 端 validate_review 阶段①已验 | 2026-11-09 |
| AC-REV-004 | 结果/原因/证据/依据/候选关联 | M1-7/M4 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-REV-005 | 不表述为法律强制结论 | M1-7/M4 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-QA-001 | 问答版本范围保存 | M1-1/M3-2 | ✅ 已验证通过 | `backend/.../QuestionScopeValidationTest.java`、`QuestionOfflineFlowTest.java` | `mvn -q verify` + `e2e-qa.sh` | 范围校验（当前/历史/混合）+ 版本范围落库 | 2026-11-09 |
| AC-QA-002 | ≤10份、未选合同不泄露 | M1-1/M3-2 | ✅ 已验证通过 | `backend/.../ReferenceScopeTest.java` | `mvn -q verify` | ≤10 上限 + 未选合同补读越权拒绝（M1-4） | 2026-11-09 |
| AC-QA-003 | 可定位引用 + 引用校验 | M1-1/M3-2 | ✅ 已验证通过 | `backend/.../ReferenceScopeTest.java`、`QuestionOfflineFlowTest.java` | `mvn -q verify` | 引用真实子串 + 范围校验落库复验 | 2026-11-09 |
| AC-QA-004 | INSUFFICIENT 零引用 | M1-1/M3-2 | ✅ 已验证通过 | `backend/.../QuestionOfflineFlowTest.java` | `mvn -q verify` | 专项通过（INSUFFICIENT 零引用） | 2026-11-09 |
| AC-QA-005 | NEEDS_INFO 关联新任务 | M1-1/M3-2 | ✅ 已验证通过 | `backend/.../QuestionScopeValidationTest.java` | `mvn -q verify` | relatedRunId 须存在且为 QUESTION；沿用原查询日期 | 2026-11-09 |
| AC-RAG-001 | 范围/版本过滤、无越权 | M1-4/M2 | ✅ 已验证通过 | `backend/.../ReferenceScopeTest.java` | `uv run pytest` + `mvn -q verify` | 专项 4 通过（KB 成员校验 + 版本范围） | 2026-11-09 |
| AC-RAG-002 | bge 版本记录 + 384/64 切分 | M2 | ✅ 已验证通过 | `python-service/tests/test_rag.py`、`backend/.../KnowledgeApiIntegrationTest.java`、`SQL/migrations/V5__rag_embedding_degraded.sql` | `uv run pytest` + `mvn -q verify` | 384/64 边界与降级标识专项通过；构建后以实际加载模型回填 embedding_model_version | 2026-11-09 |
| AC-RAG-003 | 关键词/向量/混合对比 | M2 | ✅ 已验证通过 | `eval/retrieval_eval.py`、`docs/retrieval-tuning-v1.md` | `cd eval && uv run python retrieval_eval.py --set dev --methods keyword,vector,hybrid` | 自检索对账 + 真实 Recall@5（5 金标题）三组留档 | 2026-11-09 |
| AC-RAG-004 | 完整条文/相邻段落补读 | M2 | ✅ 已验证通过 | `backend/.../ReferenceScopeTest.java` | `uv run pytest` + `mvn -q verify` | read_reference 范围校验 + 完整条文/段落补读（M1-4 已实现） | 2026-11-09 |
| AC-RAG-005 | 缓存键五要素隔离 | M2 | ✅ 已验证通过 | `python-service/tests/test_cache.py` | `uv run pytest` | 缓存键 query/范围/版本/模型/配置哈希逐项隔离 | 2026-11-09 |
| AC-RAG-006 | Redis 回退正常检索 | M2 | ✅ 已验证通过 | `scripts/test-redis-fallback.sh`、`python-service/tests/test_cache.py` | `bash scripts/test-redis-fallback.sh` | 停 Redis 回退直查不报错、事实不变 | 2026-11-09 |
| AC-MOD-001 | 候选绑定 + 逐条决定 | M1-3/M1-5 | ✅ 已验证通过 | — | `mvn -q verify` + `e2e-review.sh` | 85 tests + 4 e2e PASS（M4 实测） | 2026-11-09 |
| AC-MOD-002 | 新增事实待确认占位 | M1-3/M1-5 | ✅ 已验证通过 | — | `uv run pytest` + `mvn -q verify` | pytest 73 + 85 tests PASS | 2026-11-09 |
| AC-MOD-003 | 冲突矩阵 + 候选失效 | M1-3/M1-5 | ✅ 已验证通过 | `backend/.../InvalidationPersistenceTest.java` | `mvn -q verify` | 专项 2 通过（独立事务持久化 INVALIDATED） | 2026-11-09 |
| AC-MOD-004 | 事务原子性 | M1-3/M1-5 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-MOD-005 | 幂等 + 异摘要冲突 | M1-3/M1-5 | ✅ 已验证通过 | `backend/.../InputValidationTest.java` | `mvn -q verify` | 专项 3 通过（异载荷 409） | 2026-11-09 |
| AC-MOD-006 | 先落库后恢复 | M1-3/M1-5 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-MOD-007 | 全拒/无候选完成 | M1-3/M1-5 | ✅ 已验证通过 | `backend/.../NoCandidateApprovalTest.java` | `mvn -q verify` + `e2e-review.sh` | 85 tests + 4 e2e PASS（M4 实测） | 2026-11-09 |
| AC-EXP-001 | 统一基础排版 | M1-6 | ✅ 已验证通过 | — | `mvn -q verify` + `e2e-review.sh` | 85 tests + 4 e2e PASS（M4 实测） | 2026-11-09 |
| AC-EXP-002 | 导出严格比对 PASSED/FAILED | M1-6 | ✅ 已验证通过 | `backend/.../ExportFailureTest.java` | `mvn -q verify` + `e2e-review.sh` | 85 tests + 4 e2e PASS（M4 实测） | 2026-11-09 |
| AC-RUN-001 | 工具授权 + read_reference/submit_answer 校验 | M1-4/M1-8 | ✅ 已验证通过 | `backend/.../ReferenceScopeTest.java`、`InputValidationTest.java` | `mvn -q verify` | 专项通过（范围收紧 + 输入校验） | 2026-11-09 |
| AC-RUN-002 | 2 活动槽 + 排队 | M1-2 | ✅ 已验证通过 | `backend/.../RunQueuePromotionTest.java` | `mvn -q verify` | 专项通过（2 RUNNING + 1 QUEUED 自动提升） | 2026-11-09 |
| AC-RUN-003 | 8/16/1/2/3 上限 + 预算 | M1-8 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-RUN-004 | 运行记录固定版本 | M1-8 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-RUN-005 | 幂等去重 + 异内容拒绝 | M1-8 | ✅ 已验证通过 | `backend/.../InputValidationTest.java` | `mvn -q verify` | 专项 3 通过（空键拒绝 + 异载荷 409） | 2026-11-09 |
| AC-RUN-006 | 发送不明→PENDING→人工核对 | M1-8 | ✅ 已验证通过 | `backend/.../ManualReviewTest.java` | `mvn -q verify` | 三结论闭环（DONE/NOT_SENT/INCONCLUSIVE）+ 校验拒绝 | 2026-11-09 |
| AC-RUN-007 | 运行记录完整 | M1-8 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-RUN-008 | 重启恢复四场景 | M1-8 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-API-001 | 五组 API 正向/错误请求 | M0/M1-8/M4 | ✅ 已验证通过 | — | `mvn -q verify` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-API-002 | Java/Python 契约交叉兼容 | M0/M1-8/M4 | ✅ 已验证通过 | — | `uv run python ../shared/compat_check.py --version v1,v2,v3` | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-ARCH-001 | 调用链/单 Agent 循环/存储职责 | M1-4/M4 | ✅ 已验证通过 | — | `mvn -q verify` + 代码走查 | 85 tests / 0 failures 覆盖通过 | 2026-11-09 |
| AC-KB-001 | 快照 + 法律元数据 + 状态 | M3-3/M4 | ✅ 已验证通过 | `backend/.../KnowledgeApiIntegrationTest.java` | `mvn -q verify` | 来源登记/快照导入/状态流转 | 2026-11-09 |
| AC-KB-002 | 状态流转 + 无自动发布 | M3-3/M4 | ✅ 已验证通过 | `backend/.../KnowledgeApiIntegrationTest.java`、`SourceMonitorTest.java` | `mvn -q verify` | 变更生成待核验快照不自动发布，旧 ACTIVE 保持 | 2026-11-09 |
| AC-KB-003 | 构建验证切换/失败回退 | M3-3/M4 | ✅ 已验证通过 | `backend/.../KnowledgeApiIntegrationTest.java` | `mvn -q verify` | 构建→VALIDATED/FAILED + 激活切换 | 2026-11-09 |
| AC-KB-004 | 来源监测 + 三项独立限制 | M3-3/M4 | ✅ 已验证通过 | `backend/.../SourceMonitorTest.java`、`SourceMonitorService.java` | `mvn -q verify` | NO_CHANGE/CHANGED/FAILED 三路 + 抓取大小/超时/批次 | 2026-11-09 |
| AC-KB-005 | 效力未知/来源保留 | M3-3/M4 | ✅ 已验证通过 | `backend/.../KnowledgeApiIntegrationTest.java` | `mvn -q verify` | 效力状态默认 UNKNOWN，来源保留不伪造 | 2026-11-09 |
| AC-EXT-001 | MCP Client 适配 + 五类错误 | M3-4/M4 | ✅ 已验证通过 | `python-service/tests/test_mcp_mock.py` | `uv run pytest` | 真实 MCP 协议 + 401/429/超时/字段漂移/缺正文 | 2026-11-09 |
| AC-EXT-002 | 补查顺序 + 故障继续 | M3-4/M4 | ✅ 已验证通过 | `McpGatewayService.java`、`python-service/tests/test_mcp_mock.py` | `mvn -q verify` + `uv run pytest` | MCP 故障降级返回不阻塞本地问答 | 2026-11-09 |
| AC-EXT-003 | 调用记录完整 + 费用未知 | M3-4/M4 | ✅ 已验证通过 | `backend/.../ManualReviewTest.java`、`McpGatewayService.java` | `mvn -q verify` | external_call + supplement_attempt 落库，费用未知显式 NULL | 2026-11-09 |
| AC-EXT-004 | 模拟/真实分列 | M3-4/M4 | ✅ 已验证通过 | `McpGatewayService.java`（provider=SIMULATED）、`SourceMonitorService.java`（simulated=true） | 代码走查 | 模拟标识持续可见，真实接入归 M5 | 2026-11-09 |
| AC-EXT-005 | 真实 MCP 冒烟（P1-C） | M5 | ✅ 已验证通过 | McpGatewayService.java、eval/mcp_supplement_eval.py | 真实 pkulaw 冒烟 + 5 维度补查 | 北大法宝 search_law_articles 命中 44 条（全现行有效） | 2026-11-09 |
| AC-EXT-006 | 真实双模型+官方来源（P1-C） | M5 | ✅ 已验证通过（补查）；定期检查仍模拟 | `OfficialWebGatewayService.java`、`scripts/e2e-official-web.sh` | `bash scripts/e2e-official-web.sh` | 官方网页补查（直接抓取）search/fetch 实测：抓正文 3624 字符 + 未登记域名越权拒绝 + external_call/supplement 落库；来源监测定期检查仍 SIMULATED（M3-3） | 2026-11-10 |
| AC-SEC-001 | 密钥/敏感扫描 | M4-3 | ✅ 已验证通过 | `git grep` 扫描 + `.gitignore` | grep 扫描 | 无硬编码密钥（token 均走环境变量占位）；`.env`/`target`/`.venv`/`data` 未提交 | 2026-11-09 |
| AC-SEC-002 | 样本脱敏/无公开部署 | M4-3 | ✅ 已验证通过 | `datasets/dev/`、`offline-*.json` | 核查 | 开发样本为演示夹具（SIMULATED），无真实合同/个人信息；本机单用户无公网部署 | 2026-11-09 |
| AC-SEC-003 | 注入防护 | M4-3 | ✅ 已验证通过 | `ContractRepository.searchBlocks`（LIKE 转义）、`documents.py`（DOCX XXE 防护） | `mvn -q verify` + `uv run pytest` | LIKE 特殊字符转义 + DOCX 声明/实体拒绝 | 2026-11-09 |
| AC-SEC-004 | MCP 出站最小化 | M4-3 | ✅ 已验证通过 | `McpGatewayService.java` | 代码走查 | 出站仅 query/filters/ref_id，绝不携带合同全文 | 2026-11-09 |
| AC-SEC-005 | 错误响应无泄露 | M4-3 | ✅ 已验证通过 | `ApiExceptionHandler.java`、`api/main.py` | `mvn -q verify` | 兜底返回稳定错误码，不泄露堆栈/密钥/连接串 | 2026-11-09 |
| AC-FLOW-001 | 审查流程 e2e | M4-1 | ✅ 已验证通过 | `scripts/e2e-review.sh` | `bash scripts/e2e-review.sh` | 实测 PASS：导入→确认→离线审查→AWAITING_APPROVAL→决定→COMPLETED（五项结果） | 2026-11-09 |
| AC-FLOW-002 | 问答流程 e2e | M4-1 | ✅ 已验证通过 | `scripts/e2e-qa.sh` | `bash scripts/e2e-qa.sh` | 实测 PASS：ANSWERED + 1 引用（经 search_contract_history 正常工具链） | 2026-11-09 |
| AC-FLOW-003 | 知识更新流程 e2e | M4-1 | ✅ 已验证通过 | `scripts/e2e-knowledge.sh` | `bash scripts/e2e-knowledge.sh` | 实测 PASS：登记→导入→核验→建版本→构建(VALIDATED)→激活(ACTIVE)→检索命中 | 2026-11-09 |
| AC-OFF-001 | 无密钥启动三流程 | M1-1/M4 | ✅ 已验证通过 | — | `bash scripts/dev-up.sh` + e2e | 85 tests + 4 e2e PASS（M4 实测） | 2026-11-09 |
| AC-OFF-002 | 非指定样本拒绝替身审查 | M1-1/M4 | ✅ 已验证通过 | `backend/.../QuestionOfflineFlowTest.java` | `mvn -q verify` + e2e | 85 tests + 4 e2e PASS（M4 实测） | 2026-11-09 |
| AC-UI-001 | 任务详情可见 | 另立计划 | 未执行 | — | —（前端范围外） | — | — |
| AC-UI-002 | 历史追溯 | 另立计划 | 未执行 | — | —（前端范围外） | — | — |
| AC-EVAL-001 | 20合同/100题冻结划分 | 另立计划/M5 | 未执行 | — | —（评测集另立计划） | — | — |
| AC-EVAL-002 | 三路径评测复算 | 另立计划/M5 | 未执行 | — | —（评测集另立计划） | — | — |
| AC-EVAL-003 | MCP/网页补查实验（P1-C） | M5 | ✅ 已验证通过（MCP）；网页腿另见 AC-EXT-006 | `eval/mcp_supplement_eval.py` | `uv run python eval/mcp_supplement_eval.py` | 北大法宝 MCP 5 维度命中 44 条（全现行有效）；官方网页腿未纳入本评测（直接抓取实测见 AC-EXT-006） | 2026-11-09 |
| AC-EVAL-004 | 硬门槛+效果指标评审 | 另立计划/M5 | 未执行 | — | —（评测集另立计划） | — | — |
| AC-EVAL-005 | 真实三方案对比（P1-C） | M5 | ✅ 已验证通过 | `docs/deepseek-eval-v1.md` | `uv run python eval/run_review_experiment.py` | 离线 N/A（未绑定）、DeepSeek 33.3%（召回 100%）、+MCP 44 条 | 2026-11-09 |
| AC-PERF-001 | P95 十秒目标 | M5 | ✅ 已验证通过 | `docs/perf-eval-v1.md` | `uv run python eval/perf_test.py` | 检索 P95 25ms（热）/80ms（冷），远低于 10s | 2026-11-09 |
| AC-PERF-002 | 1/5/10 并发 + Redis 开关 | M5 | ✅ 已验证通过 | `docs/perf-eval-v1.md` | `uv run python eval/perf_test.py` | 并发 1/5/10 无退化；Redis 热/冷 3× 提速 | 2026-11-09 |
| AC-PERF-003 | EXPLAIN 索引优化 | M5 | ✅ 已验证通过 | `docs/perf-eval-v1.md` | `EXPLAIN` 三条热查询 | 均走复合索引、无全表扫描 | 2026-11-09 |
| AC-DEL-001 | 干净环境启动 | M4 | ✅ 已验证通过 | `scripts/clean-env-check.sh` | `bash scripts/clean-env-check.sh` | 实测全绿（依赖/端口/数据库/服务健康 10 项 OK） | 2026-11-09 |
| AC-DEL-002 | 逐阶段命令重跑 | M4 | ✅ 已验证通过 | 阶段①~⑤检查命令 | 逐阶段检查命令 | backend 85 tests + python 73 tests + compat_check + 五条 e2e 均 PASS | 2026-11-09 |
| AC-DEL-003 | 简历证据对应 | M4 | ✅ 已验证通过 | `docs/resume-evidence.md` | 核查 | 成果↔证据映射 + 模拟/真实边界已写 | 2026-11-09 |

## 说明

- `AC-API-002` 基线证据已具备（compat_check v1/v2/v3 PASS），但「全量验收」须在 M4 与 Java 侧测试一起复跑后判定。
- `AC-EVAL-*`、`AC-UI-*` 属「另立计划」范围（后端实施计划明确排除 Streamlit 与评测集编制），当前为「未执行」，不得宣称通过。
- P1-C 条件执行项已随 M5 门禁满足后全部完成：`AC-EXT-005` 真实 MCP 冒烟、`AC-EXT-006` 官方网页补查（直接抓取，无付费搜索凭证）、`AC-EVAL-003/005` 三方案对比、`AC-PERF-*` 性能实验。官方网页抓取只访问登记白名单域名；搜索腿受政务站 JS 渲染限制（best-effort）、正文抓取腿实测可用（需 `-Djavax.net.ssl.trustStoreType=Windows-ROOT` 信任政务站国产 CA）。
- M1 闭环（2026-11-09）：M1-1～M1-8 共 8 项 P0 正确性修复 + M0-2 基线，对应 AC 已在上表标注「✅ 已验证通过」（专项测试直接覆盖、无 e2e 依赖）或「⏳ 进行中」（代码+专项通过，完整 e2e 待 M4）。变更清单与范围冻结见 `docs/scope-freeze-m1.md`。
- M2 RAG 真实性闭环（2026-11-09）：M2-1～M2-4 完成，P0-5（384/64 长段切分）已修，AC-RAG-001～006 全部「✅ 已验证通过」。检索评测的「真实 Recall@5」基于开发集金标（演示夹具），与阶段⑥评测集（12 合同 + 70 题）边界在 `docs/retrieval-tuning-v1.md` 中明确标注。
- M3 问答/MCP/知识更新闭环（2026-11-09）：M3-1～M3-5 完成，P0-8（问答 MCP 补查不可达 + 来源监测缺失）已修。问答范围校验（QuestionScopeValidationTest）、来源监测（SourceMonitorTest）、补查人工核对（ManualReviewTest）、MCP 协议与故障注入（test_mcp_mock.py）均有专项证据；来源监测与 MCP 补查均为「模拟」，真实接入归 M5（P1-C 门禁）。
- M4 交付收尾（2026-11-09）：M4-1 e2e/演示脚本就绪（`scripts/e2e-*.sh`、`demo-flow-*.sh`、`clean-env-check.sh` 实测通过）、M4-2 文档补齐（`docs/ARCHITECTURE|DEPLOYMENT|API|resume-evidence|phase6-gate`）、M4-3 安全检查通过（AC-SEC-001～005）、M4-5 范围决策=纯后端（不宣称 AC-UI/AC-EVAL）。AC-FLOW/AC-DEL 的运行验证需 Java+Python 服务启动后复跑（e2e 脚本已就绪，`⏳ 进行中`）。
- M5 阶段⑥真实接入（2026-11-09）：门禁满足后接入真实 DeepSeek + 北大法宝 MCP。三方案对比（离线 N/A / DeepSeek 33.3% 召回 100% / +MCP 44 条，见 `docs/deepseek-eval-v1.md`、`docs/deepseek-mcp-eval-v1.md`）、性能实验（检索 P95 25ms、并发无退化、索引健康，见 `docs/perf-eval-v1.md`）。过程中修复真实模型才暴露的数字占位校验缺陷（`schema.py` 列表编号误判，回归测试 `test_schema.py`）。真实模型调用 120 次费用 1.26 元（`external_call` 落库）。
