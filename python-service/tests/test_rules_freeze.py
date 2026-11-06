"""规则文件冻结校验（P-M2）：两份 rules.json 必须逐字节一致且匹配冻结哈希。

修改审查规则时，必须同步 python-service 与 contract-review-agent 两份文件，
并显式更新本测试中的冻结值（见 docs/python-duality-matrix.md）。
"""

import hashlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RULES = [
    ROOT / "python-service" / "contract_service" / "rules.json",
    ROOT / "contract-review-agent" / "contract_agent" / "rules.json",
]
FROZEN_SHA256 = "b8ad2e7c9fbf6e4327a2f86ef5b334cadac1e91a5e92c2d50313339072234864"


def test_rules_json与冻结哈希一致():
    for path in RULES:
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        assert digest == FROZEN_SHA256, f"{path} 已漂移：{digest}"
