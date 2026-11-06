import json
import os
import time
from decimal import Decimal, ROUND_CEILING

import httpx

from .schema import canonical


class DeepSeek:
    label = "live"

    def __init__(self, store):
        self.store = store

    def reply(self, rid, step, messages, tools):
        if os.getenv("LIVE_ENABLED") != "true":
            raise ValueError("真实调用默认关闭；请先明确预算再设置 LIVE_ENABLED=true")
        key = os.getenv("DEEPSEEK_API_KEY", "")
        budget = Decimal(os.getenv("MODEL_BUDGET_CNY", "0"))
        ip = Decimal(os.getenv("INPUT_CNY_PER_MILLION", "0"))
        op = Decimal(os.getenv("OUTPUT_CNY_PER_MILLION", "0"))
        if not key or not all(v.is_finite() and v > 0 for v in (budget, ip, op)):
            raise ValueError("需要模型密钥、正数预算及已核实的输入输出价格")
        payload = {"model": os.getenv("DEEPSEEK_MODEL", "deepseek-flash"), "messages": messages,
                   "stream": False, "max_tokens": 6000, "thinking": {"type": "disabled"}}
        if tools:
            payload["tools"] = tools
        else:
            payload["response_format"] = {"type": "json_object"}
        # UTF-8 bytes plus overhead conservatively bound input tokens; keep reservations after success.
        reserve = int(((len(canonical(payload).encode()) + 2048) * ip + 6000 * op).to_integral_value(rounding=ROUND_CEILING))
        cached = self.store.claim(rid, step, reserve, int(budget * 1000000))
        if cached is not None:
            return cached
        started = time.monotonic()
        try:
            with httpx.Client(timeout=60, follow_redirects=False, trust_env=False) as client:
                with client.stream("POST", "https://api.deepseek.com/chat/completions", json=payload,
                                   headers={"Authorization": f"Bearer {key}"}) as response:
                    response.raise_for_status()
                    data = bytearray()
                    for chunk in response.iter_bytes():
                        data.extend(chunk)
                        if len(data) > 2 * 1024 * 1024 or time.monotonic() - started > 60:
                            raise ValueError("模型响应超限或超时")
            envelope = json.loads(data)
            choice = envelope["choices"][0]
            if choice["finish_reason"] not in {"stop", "tool_calls"}:
                raise ValueError("模型响应未正常完成")
            msg = choice["message"]
            result = {"message": {k: msg[k] for k in ("role", "content", "tool_calls") if k in msg},
                      "usage": envelope.get("usage", {}), "model": envelope.get("model", payload["model"])}
            self.store.finish_call(rid, step, result, time.monotonic() - started)
            return result
        except Exception as exc:
            self.store.uncertain_call(rid, step)
            raise RuntimeError("模型响应失败或状态不明，已保留预算；不会自动重发，请核对供应商记录") from exc


class OfflineModel:
    """Deterministic transport fixture, deliberately not a contract-review model."""
    label = "offline"

    def __init__(self, report):
        self.report = report

    def reply(self, rid, step, messages, tools):
        user = json.loads(messages[1]["content"])
        if not tools:
            message = {"role": "assistant", "content": canonical(self.report)}
        else:
            sequence = [
                ("get_review_rules", {"rule_ids": ["PAYMENT", "DELIVERY", "ACCEPTANCE", "IP", "LIABILITY"]}),
                ("read_contract_blocks", {"block_ids": user["block_ids"]}),
                ("search_contract", {"query": "付款"}),
                ("submit_review", self.report),
            ]
            name, args = sequence[min(step, 3)]
            message = {"role": "assistant", "content": None, "tool_calls": [{"id": f"call_{step}", "type": "function",
                       "function": {"name": name, "arguments": canonical(args)}}]}
        return {"message": message, "usage": {}, "model": "offline-script-not-ai"}
