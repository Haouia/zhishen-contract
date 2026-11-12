#!/usr/bin/env bash
set -euo pipefail

# 智审合同 · 演示流程 2：合同问答（M4-1 / AC-FLOW-002）
# 全程 OFFLINE / offline-dummy；离线问答夹具演示「有引用成功问答 / INSUFFICIENT」。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# 与 dev-up.sh 同源加载 .env：避免换环境后 INTERNAL_TOKEN/数据库口令不一致导致 401。
if [ -f .env ]; then
  set -a; source .env; set +a
fi

echo "================================================================"
echo " 演示流程 2：合同问答（OFFLINE / offline-dummy）"
echo " 说明：离线夹具绑定指定问题，经正常工具链产生可定位引用；非绑定样本拒绝。"
echo "================================================================"

bash "$ROOT_DIR/scripts/e2e-qa.sh"
