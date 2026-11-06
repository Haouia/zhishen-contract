import os
from typing import Any

import httpx


class GatewayError(Exception):
    """Java 网关返回的业务错误，携带稳定错误码（与 Java 侧 ErrorCode 对齐）。"""

    def __init__(self, code: str, message: str, details: dict | None = None):
        self.code = code
        self.message = message
        self.details = details or {}
        super().__init__(f"[{code}] {message}")


def _safe_json(resp: httpx.Response) -> Any:
    try:
        return resp.json()
    except ValueError:
        return {}


class GatewayClient:
    """Java 内部网关客户端（Python → Java，127.0.0.1:8080）。

    约束：无自动重试（httpx 默认 retries=0）、超时 60s、携带 INTERNAL_TOKEN。
    """

    def __init__(self, base_url: str | None = None, token: str | None = None, timeout: float = 60.0):
        self.base_url = (base_url or os.getenv("JAVA_GATEWAY_URL", "http://127.0.0.1:8080")).rstrip("/")
        self.token = token if token is not None else os.getenv("INTERNAL_TOKEN", "")
        self.timeout = timeout
        self._client = httpx.Client(timeout=timeout, follow_redirects=False, trust_env=False)

    def _headers(self) -> dict[str, str]:
        headers = {"Content-Type": "application/json"}
        if self.token:
            headers["Authorization"] = f"Bearer {self.token}"
        return headers

    def _check(self, resp: httpx.Response) -> Any:
        if resp.status_code >= 400:
            data = _safe_json(resp)
            raise GatewayError(data.get("code", "GATEWAY_HTTP_ERROR"),
                               data.get("message", resp.text), data.get("details"))
        return _safe_json(resp)

    def post(self, path: str, payload: dict) -> Any:
        try:
            resp = self._client.post(f"{self.base_url}{path}", json=payload, headers=self._headers())
        except httpx.HTTPError as exc:
            raise GatewayError("GATEWAY_UNREACHABLE", f"Java 网关不可达：{exc}") from exc
        return self._check(resp)

    def get(self, path: str) -> Any:
        try:
            resp = self._client.get(f"{self.base_url}{path}", headers=self._headers())
        except httpx.HTTPError as exc:
            raise GatewayError("GATEWAY_UNREACHABLE", f"Java 网关不可达：{exc}") from exc
        return self._check(resp)

    def health(self) -> dict:
        """Java 网关健康检查（GET /actuator/health）：非 2xx 视为网关错误。"""
        return self.get("/actuator/health")

    def run_context(self, run_id: str) -> dict:
        """获取运行上下文：固定五要素 + 合同 Document + 允许工具清单 + 计数上限。"""
        return self.post(f"/internal/gateway/run/{run_id}/context", {})

    def model_call(self, run_id: str, step_no: int, messages: list, tools: list | None) -> dict:
        """模型单次调用（Java 网关做 claim/预算/去重/状态流转）。"""
        return self.post("/internal/gateway/model/call",
                          {"runId": run_id, "stepNo": step_no, "messages": messages, "tools": tools})

    def tool_execute(self, run_id: str, tool: str, arguments: dict) -> dict:
        """工具执行（Java 网关做授权 + 计数上限 + 数据访问）。"""
        return self.post("/internal/gateway/tools/execute",
                          {"runId": run_id, "tool": tool, "arguments": arguments})

    def apply_decision(self, run_id: str, accepted: list[str]) -> dict:
        """修改决定应用（Java 网关做幂等落库；resume 时命中返回既有版本）。"""
        return self.post("/internal/gateway/review/apply-decision",
                          {"runId": run_id, "acceptedIds": accepted, "operator": "system"})
