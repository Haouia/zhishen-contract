# 06 · DeepSeek 第二阶段联调与验收报告

验收日期：2026-10-14。范围：**受控真实厂商联调与业务闭环验收**。本报告不等同于法律质量认证、生产安全审计或公网发布批准。

## 1. 本阶段目标与结论

| 目标 | 结论 |
|---|---|
| 明确供应商来源 | 已完成：外部调用模式仍为 `mode=http`，DeepSeek 报告与请求保存 `provider=deepseek`；通用兼容接口保存 `provider=http-compatible` |
| 启动前安全预检 | 已完成：专用脚本校验密钥存在、官方 HTTPS 主机与路径、`deepseek-flash`、8192–16384 token 上限；不联网、不打印密钥 |
| 真实业务闭环 | 已完成：浏览器/API 同源业务接口 → MySQL 请求预留 → DeepSeek → 独立输出校验 → 报告/用量入库 → 导出 → 同版本复用 |
| 页面来源展示 | 已完成：侧边栏、报告归档、报告详情和导出显示 DeepSeek 与实际模型；历史报告不改写 |
| 虚构质量样例集 | 已建立 5 类样例；只对完整条款样例执行了一次真实业务链路，尚未做批量法律质量评估 |
| 生产可用性 | **未达到**：同步调用、无 durable worker/对账恢复后台、无完整 attempt 账本、无批量标注质量门槛 |

## 2. 配置与密钥处理

专用入口：

```powershell
. .\.runtime\local-env.ps1
.\scripts\check-deepseek-config.ps1
.\scripts\start-deepseek.ps1 -Build
```

固定配置：

- Endpoint：`https://api.deepseek.com/chat/completions`
- 请求模型：`deepseek-flash`
- 默认 `MODEL_MAX_TOKENS=8192`
- 密钥来源：本机 `DEEPSEEK_API_KEY`；运行时映射到服务端 `MODEL_API_KEY`
- 网页仅获得 `provider`、`model`、`prompt_version` 与目标主机名，不获得密钥或完整 URL

`scripts/check-deepseek-config.ps1` 只做本地检查，不向 DeepSeek 发请求。Java 启动时也只验证配置，不做探活式付费请求。

## 3. 代码与数据变更

- `ReviewProvider` 增加 `providerName()`。
- `HttpLlmReviewProvider` 根据官方主机派生 `deepseek`，其他兼容接口派生 `http-compatible`。
- `ReviewApplicationService` 将供应商写入 `reports.provider` 与 `review_requests.provider`；`mode` 继续承担“模拟/外部调用”兼容语义。
- `ModelSettings` 对 DeepSeek 官方地址、路径、模型名和 token 上限 fail closed。
- 报告 JSON/Markdown、前端报告卡片和详情显示供应商；V2 表结构已有字段，因此本阶段不伪造 V3 迁移，也不回写历史 `provider=http` 记录。
- 同一正文版本已有同模式报告时直接复用，不再次调用供应商。

## 4. 真实调用记录

### 4.1 第一阶段协议级调用（历史）

- 第一次：`max_tokens=4096`，响应未正常结束，适配器拒绝，不生成报告；可能计费。
- 第二次：成功，模型 `deepseek-flash`，826 prompt + 3839 completion = 4665 total tokens；五项结构和证据校验通过。
- 证据：`verification/deepseek-live-test.txt`。

### 4.2 第二阶段业务链路调用（本阶段新增一次）

测试：`DeepSeekBusinessFlowIT`。它只允许本机 loopback 的 `zhishen_test`，只发送测试源码内硬编码的虚构合同。

结果：

- Spring Boot 随机端口启动、Flyway V2 校验成功。
- 创建虚构合同并明确提交 `version_id` 与外发同意。
- DeepSeek 返回后通过五项结构与原文证据校验。
- 报告：`mode=http`、`provider=deepseek`、`model_name=deepseek-flash`、`sample_id=null`。
- 请求状态：`SUCCEEDED`；本次 total tokens：**4264**。
- 第二次提交同一版本返回 `reused=true`，每日调用计数仍为 1，没有再次外发。
- JSON 导出包含 DeepSeek 来源，未包含密钥。
- 证据：`verification/deepseek-business-flow.txt`。

本项目截至本报告共实际发起 3 次 DeepSeek 请求：1 次未完整、2 次成功；三次都可能以供应商账单为准。

## 5. 浏览器与回归结果

| 验证 | 结果 | 证据 |
|---|---|---|
| Java + MySQL 全量回归 | 70/70 通过，0 失败，0 跳过 | `verification/phase2-mysql-regression.txt` |
| 本地假模型浏览器回归 | 10/10 步通过 | `verification/phase2-browser-model.txt`、`verification/model-browser-tests.json` |
| 已有 DeepSeek 报告浏览器展示 | 5 项通过，0 外部调用 | `verification/deepseek-browser-view.txt`、`verification/deepseek-view-tests.json` |
| DeepSeek 报告截图 | 已生成 | `verification/deepseek-business-report.png` |
| 前端 JavaScript 语法 | `node --check` 通过 | 本轮命令记录 |
| 专用启动预检 | 通过，密钥仅报告 present | `scripts/check-deepseek-config.ps1` |

浏览器展示测试没有点击“生成报告”，只读取第二阶段已经入库的报告，因此没有额外模型调用。

## 6. 虚构质量样例集

文件：`src/test/resources/deepseek-quality-cases.json`。

1. 条款相对完整。
2. 缺少付款、知识产权与责任上限。
3. 验收标准与时间含糊。
4. 合同正文内含提示注入字符串。
5. 付款与交付条件互相矛盾。

普通测试只验证样例集版本、虚构标识、唯一 ID 和五项规则/提示边界覆盖，不会批量调用真实模型。当前只完成 Q1 类业务联调；不能据此声称模型法律结论正确、误报率达标或已通过回归评测。

## 7. 已知限制与第三阶段入口

- 外部调用仍是同步请求；Java 进程崩溃或网络结果不确定时缺少自动对账 worker。
- `review_requests` 只保存聚合状态和 attempt_count，不是逐次费用账本。
- 没有管理员恢复/核对界面、分布式并发控制、按金额预算和供应商账单对账。
- 没有 Word/PDF/OCR、脱敏流水线、企业知识库/RAG 和引用授权管理。
- 仅使用纯虚构文本联调；未评估供应商对真实合同的数据保留、地区、账户策略与法律合规要求。
- Spring Boot 3.5.0 本阶段未升级，也未完成依赖漏洞审计、渗透测试、备份恢复演练和容量测试。

第三阶段建议先做：**持久任务/worker + 租约心跳 + attempt 明细 + 不确定请求人工对账 + 管理员状态页 + 分布式限流/金额预算**。完成这些可靠性能力后，再扩大文件解析、RAG 与批量质量评估。
