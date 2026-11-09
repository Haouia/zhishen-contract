# 评测集冻结清单（FREEZE-v1）

> 自编评测集：合同与题目均为模拟内容，与开发集（datasets/dev）隔离。
> 冻结后 SHA-256 锁定；任何修改需重新冻结并更新本清单。

## 产物

| 文件 | SHA-256 |
|---|---|
| questions.json | 76850f68223e4b4d48b7ba33082172fd52c5e2a1d51e2fea73a12b603cb28ce1 |
| kb.json | e0dcd876578b1513de14b7a3d3f9f3d661ef524795e6470f7f6b0acef2383065 |
| contracts/eval-01.txt | 84d4c921b0a5a585aab360e1c54ac1c8b18a8bddf727822369b0694a6f6a3e16 |
| contracts/eval-02.txt | 6ad0ef0ee9506462735fde38735fa9e27fe1c23ac25bf433bd22388204237a55 |
| contracts/eval-03.txt | af9e7e1240170e3ed3880707c314a2ea81ab17de76e263915f4e7bfcc40360a2 |
| contracts/eval-04.txt | b729e726c3d7df76971b508ff67f5f0eaf8f0ec6fa8b70a23d95345fc46b2ab6 |
| contracts/eval-05.txt | 6cdd2499383eba34984741d0c8ec8328e9f6c7de07a38d55e3326e39a02e2367 |
| contracts/eval-06.txt | 0a65e22562f7fde0d28a8ddb7596f6fec3a2197f535146c9f2819d43ea82a1df |
| contracts/eval-07.txt | 212645995bb5056634b6a0ec5dadf65fa3c8f4c4e1cd95cd70e778d3d33c4d6f |
| contracts/eval-08.txt | 272d55d53cf74ee3601b3aa1dfdcb38fb1db7d181b40fa2b639716fbe63f36b3 |
| contracts/eval-09.txt | 72eda9ca45f8afbfbe1e7877019c09a6159d0add61fc89d7e32054c241185011 |
| contracts/eval-10.txt | 49ca54cc34a46e0ef771680b67280321ceec4206ac20232ce0ee2bd577f3d554 |
| contracts/eval-11.txt | e80c3c4941f3573464b5749f31ed047dc23c5a06e535aa7f57ca2cc7efdaaddc |
| contracts/eval-12.txt | c8bb72ab86de6b22f777fae6d0e4f35052ab3b7060951487c8add32d465c593e |

## 合同 issue 画像（ground truth）

| 合同 | 标题 | RISK 维度 |
|---|---|---|
| eval-01.txt | 上游回款依赖 | PAYMENT |
| eval-02.txt | 无限增项 | DELIVERY |
| eval-03.txt | 单方满意验收 | ACCEPTANCE |
| eval-04.txt | 未付款即转移IP | IP |
| eval-05.txt | 责任上限缺失 | LIABILITY |
| eval-06.txt | 付款交付双问题 | PAYMENT、DELIVERY |
| eval-07.txt | 验收责任双问题 | ACCEPTANCE、LIABILITY |
| eval-08.txt | 全维度问题 | PAYMENT、DELIVERY、ACCEPTANCE、IP、LIABILITY |
| eval-09.txt | 正常合同 | （无，全 NO_ISSUE） |
| eval-10.txt | 付款期限矛盾 | PAYMENT |
| eval-11.txt | 既有技术混淆 | IP |
| eval-12.txt | 无限期等待 | PAYMENT、ACCEPTANCE |

## 统计

- 合同数：12（12）
- 题目数：70（70 = 60 审查 + 10 知识）
- 知识库块数：10（10）
