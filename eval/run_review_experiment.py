"""阶段⑥ 真实模型审查评测：DeepSeek 跑 12 份评测合同，统计五项判断 vs ground truth 一致率。

用法（需先启动 Java+Python 服务）：
    uv run python eval/run_review_experiment.py

对每份评测合同：导入 → 正文/主体确认 → 创建 DeepSeek 审查 → 等待 → 取五项 findings，
与 contracts/*.meta.json 的 expected_findings 对比（RISK 命中 / NO_ISSUE 一致 / 漏报 / 误报 / 不确定）。
"""

import json
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EVAL = ROOT / "datasets" / "eval"
JAVA = "http://127.0.0.1:8080"
DEEPSEEK_PROFILE = "aaaaaaaa-0000-4000-8000-000000000003"


def post(path, payload):
    req = urllib.request.Request(
        JAVA + path,
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=180) as r:
        return json.loads(r.read())


def get(path):
    with urllib.request.urlopen(JAVA + path, timeout=120) as r:
        return json.loads(r.read())


def run_review(content, model_profile_id, idem_key):
    imp = post("/api/contracts/import", {"text": content})
    cid, vid = imp["contractId"], imp["versionId"]
    cc = post(f"/api/contracts/{cid}/versions/{vid}/confirmations",
              {"type": "CONTENT", "confirmedBy": "exp"})["id"]
    pc = post(f"/api/contracts/{cid}/versions/{vid}/confirmations",
              {"type": "PARTY", "partyName": "甲方", "partyRole": "SERVICE_PROVIDER",
               "confirmedBy": "exp"})["id"]
    body = {"contractVersionId": vid, "contentConfirmationId": cc, "partyConfirmationId": pc,
            "modelProfileId": model_profile_id, "idempotencyKey": idem_key}
    run_id = post("/api/reviews", body)["runId"]
    status = "RUNNING"
    for _ in range(90):
        status = get(f"/api/runs/{run_id}").get("status")
        if status in ("AWAITING_APPROVAL", "COMPLETED", "FAILED"):
            break
        time.sleep(3)
    if status == "FAILED":
        return {"runId": run_id, "error": get(f"/api/runs/{run_id}").get("errorMessage")}
    result = get(f"/api/reviews/{run_id}/result")
    findings = {f["rule_id"]: f["status"]
                for f in result.get("report", {}).get("findings", [])}
    return {"runId": run_id, "findings": findings}


def compare(found, expected):
    correct = miss = false_pos = uncertain = 0
    for rule, exp in expected.items():
        got = found.get(rule, "MISSING")
        if got == "UNCERTAIN":
            uncertain += 1
        elif exp == "RISK" and got in ("RISK", "MISSING"):
            correct += 1
        elif exp == "NO_ISSUE" and got == "NO_ISSUE":
            correct += 1
        elif exp == "RISK" and got == "NO_ISSUE":
            miss += 1
        elif exp == "NO_ISSUE" and got in ("RISK", "MISSING"):
            false_pos += 1
    total = len(expected)
    return {"correct": correct, "miss": miss, "false_pos": false_pos,
            "uncertain": uncertain, "total": total, "accuracy": round(correct / total, 4)}


def main():
    rows = []
    agg = {"correct": 0, "miss": 0, "false_pos": 0, "uncertain": 0, "total": 0}
    for i in range(1, 13):
        name = f"eval-{i:02d}"
        content = (EVAL / "contracts" / f"{name}.txt").read_text(encoding="utf-8")
        meta = json.loads((EVAL / "contracts" / f"{name}.meta.json").read_text(encoding="utf-8"))
        print(f"==> {name} {meta['title']}（issues={meta['issues']}）")
        r = run_review(content, DEEPSEEK_PROFILE, f"exp-ds-{name}-{int(time.time())}")
        if "error" in r:
            print(f"    失败：{r['error']}")
            rows.append({"contract": name, "error": r["error"]})
            continue
        c = compare(r["findings"], meta["expected_findings"])
        for k in ("correct", "miss", "false_pos", "uncertain", "total"):
            agg[k] += c[k]
        rows.append({"contract": name, "title": meta["title"],
                     "findings": r["findings"], "expected": meta["expected_findings"], "cmp": c})
        print(f"    一致率={c['accuracy']} 命中={c['correct']} 漏报={c['miss']} 误报={c['false_pos']} 不确定={c['uncertain']}")

    agg["accuracy"] = round(agg["correct"] / max(1, agg["total"]), 4)
    print(f"\n===== 汇总：DeepSeek 一致率={agg['accuracy']}（{agg['correct']}/{agg['total']}）"
          f" 漏报={agg['miss']} 误报={agg['false_pos']} 不确定={agg['uncertain']} =====")

    report = {
        "model": "deepseek-chat",
        "dataset": "datasets/eval（12 合同 × 5 维度 = 60）",
        "aggregate": agg,
        "rows": rows,
    }
    out = EVAL / "review-experiment-v1.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"报告写入：{out}")


if __name__ == "__main__":
    main()
