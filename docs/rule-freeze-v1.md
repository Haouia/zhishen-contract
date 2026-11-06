# 规则冻结 · service-provider-v1

整理日期：2026年11月04日。本文锁定审查规则的首个版本，作为阶段②起「规则版本」机制的基准。

## 1. 冻结版本

| 项 | 值 |
|---|---|
| 版本标签 | `service-provider-v1` |
| 规范化 JSON SHA-256 | `ef2079cc058cbdf2234d7b6d234f1d9d2d61a8ebb087352673242762eba58a8c` |
| 来源文件（Python 侧） | `contract-review-agent/contract_agent/rules.json` |
| 来源种子（MySQL 侧） | `SQL/migrations/V2__reference_data.sql` → `review_rule_version` |

## 2. 规范化口径

规范化 = `json.dumps(obj, ensure_ascii=False, sort_keys=True, separators=(",", ":"))`，再对 UTF-8 字节取 SHA-256。Python 侧用 `schema.digest(canonical(...))` 计算。

校验结论：Python 侧 `rules.json` 规范化 SHA-256 与 MySQL V2 种子 `review_rule_version` 记录**完全一致**，无需新增 `V4` 迁移。

## 3. 五项规则

| id | 名称 | 核心检查 |
|---|---|---|
| PAYMENT | 付款条件 | 金额、付款触发条件、明确期限；关注无限期等待、单方满意、上游回款后才付款、矛盾约定 |
| DELIVERY | 交付范围 | 交付成果、范围、时间、变更机制；关注无限增项、无范围附件、单方无限变更 |
| ACCEPTANCE | 验收机制 | 验收标准、反馈期限、争议处理；关注纯主观满意、无限期验收、无限次免费修改 |
| IP | 知识产权 | 成果权属、转移条件、既有技术、第三方材料边界；关注未付款即转移、既有技术一并转让 |
| LIABILITY | 责任限制 | 责任范围、赔偿上限、间接损失、双方义务；关注无限赔偿、单方承担全部第三方责任 |

> 定位声明（随版本冻结）：**技术服务承接方的商业风险清单，不是法律意见或法条解释；主体由用户确认，不按甲乙方推断。**

## 4. 变更流程

1. 任何规则内容变更 = 新 `review_rule_version`（如 `service-provider-v2`），**不原地修改** `service-provider-v1`。
2. 变更须新增 Flyway 迁移（`V4__...sql` 起），插入新版本并切换 `ACTIVE`（生成列唯一索引保证全局至多一个 ACTIVE）。
3. 同步更新 Python 侧 `rules.json` 并重算规范化 SHA-256；两侧一致才可进入下一阶段。
4. 旧版本保留，用于历史任务的规则回溯。

## 5. 运行时权威源

- **MySQL `review_rule_version` / `review_rule` 为运行时唯一权威源**（阶段② Java 读取）。
- Python 侧 `rules.json` 仅用于旧项目（`contract-review-agent`）离线测试；阶段②复制改造后，Python 不再直读本地规则，避免双源漂移。
