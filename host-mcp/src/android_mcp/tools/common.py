"""Shared runtime container and trace/policy execution helpers for MCP tools."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any
from android_mcp.bridge.base import BridgeError, DeviceBridge
from android_mcp.config import Settings
from android_mcp.policy.engine import PolicyEngine
from android_mcp.storage.db import TraceStore


@dataclass
class AppRuntime:
    settings: Settings
    bridge: DeviceBridge
    policy: PolicyEngine
    traces: TraceStore

    def record(
        self,
        *,
        tool_name: str,
        request_payload: dict[str, Any],
        response_payload: Any,
        success: bool,
    ) -> None:
        task_id = self.policy.active_task.task_id if self.policy.active_task else None
        self.traces.record_trace(
            tool_name=tool_name,
            request_payload=self.policy.sanitize_payload(request_payload),
            response_payload=self.policy.sanitize_payload(response_payload),
            success=success,
            task_id=task_id,
        )


def error_response(message: str, *, code: str = "error", **extra: Any) -> dict[str, Any]:
    payload: dict[str, Any] = {"ok": False, "error_code": code, "error": message}
    payload.update(extra)
    return payload


def handle_bridge_exception(exc: Exception) -> dict[str, Any]:
    if isinstance(exc, BridgeError):
        return error_response(str(exc), code="bridge_error")
    return error_response(str(exc), code="unexpected_error")
