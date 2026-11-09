#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 演示流程 1：合同审查（M4-1 / AC-FLOW-001）
# 全程 OFFLINE / offline-dummy 离线替身；无真实模型、真实密钥、公网依赖。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

echo "================================================================"
echo " 演示流程 1：合同审查（OFFLINE / offline-dummy）"
echo " 说明：离线替身命中 dev-01 样本，生成五项审查 + 修改候选，人工决定后完成。"
echo "================================================================"

bash "$ROOT_DIR/scripts/e2e-review.sh"
