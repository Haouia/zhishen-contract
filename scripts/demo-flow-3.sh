#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 演示流程 3：知识更新（M4-1 / AC-FLOW-003）
# 全程 SIMULATED 演示夹具（自编示例指引，非真实法规）。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

echo "================================================================"
echo " 演示流程 3：知识更新（SIMULATED 演示夹具）"
echo " 说明：登记来源 → 导入快照 → 核验 → 建版本 → 构建 → 激活 → 检索。"
echo " 内容为自编示例指引，非真实法规，界面持续标识「演示/模拟」。"
echo "================================================================"

bash "$ROOT_DIR/scripts/e2e-knowledge.sh"
