"""Tests for Set 1: App management tools."""

from __future__ import annotations

import json
import pytest
from android_mcp.models import TaskSession


async def _call_tool(mcp, name: str, arguments: dict | None = None) -> dict:
    raw = await mcp.call_tool(name, arguments or {})
    # FastMCP returns either (content_list, structured_dict) or list[TextContent]
    if isinstance(raw, tuple) and len(raw) == 2 and isinstance(raw[1], dict):
        return raw[1]
    contents = raw[0] if isinstance(raw, tuple) else raw
    if isinstance(contents, list) and contents:
        first = contents[0]
        text = getattr(first, "text", None)
        if text:
            return json.loads(text)
    raise AssertionError(f"Unexpected MCP call_tool return shape for {name}: {raw!r}")


@pytest.mark.anyio
async def test_list_installed_apps_filters(mock_runtime):
    mcp, _ = mock_runtime
    res = await _call_tool(mcp, "list_installed_apps", {"launchable_only": True})
    assert res["ok"] is True
    pkgs = {app["package_name"] for app in res["apps"]}
    assert "com.google.android.apps.messaging" in pkgs
    assert "com.android.providers.telephony" not in pkgs

    all_res = await _call_tool(
        mcp, "list_installed_apps", {"include_system": True, "launchable_only": False}
    )
    all_pkgs = {app["package_name"] for app in all_res["apps"]}
    assert "com.android.providers.telephony" in all_pkgs


@pytest.mark.anyio
async def test_resolve_app_spoken_aliases(mock_runtime):
    mcp, _ = mock_runtime
    res = await _call_tool(mcp, "resolve_app", {"alias_or_name": "messages"})
    assert res["ok"] is True
    assert res["best_match"]["package_name"] == "com.google.android.apps.messaging"

    dialer = await _call_tool(mcp, "resolve_app", {"alias_or_name": "dialer"})
    assert dialer["best_match"]["package_name"] == "com.google.android.dialer"


@pytest.mark.anyio
async def test_launch_app_and_foreground_tracking(mock_runtime):
    mcp, _ = mock_runtime
    launched = await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})
    assert launched["ok"] is True
    assert launched["package_name"] == "com.google.android.apps.messaging"

    fg = await _call_tool(mcp, "get_foreground_app")
    assert fg["ok"] is True
    assert fg["package_name"] == "com.google.android.apps.messaging"
    assert fg["window_title"] == "Messages"


@pytest.mark.anyio
async def test_blocked_package_denied_by_policy(mock_runtime):
    mcp, _ = mock_runtime
    res = await _call_tool(mcp, "launch_app", {"package_name": "com.x8bit.bitwarden"})
    assert res["ok"] is False
    assert res["error_code"] == "policy_denied"
    assert res["requires_intervention"] is True


@pytest.mark.anyio
async def test_open_app_settings_and_deep_link(mock_runtime):
    mcp, _ = mock_runtime
    settings_res = await _call_tool(
        mcp, "open_app_settings", {"package_name": "com.whatsapp"}
    )
    assert settings_res["ok"] is True
    assert settings_res["package_name"] == "com.android.settings"

    deep = await _call_tool(
        mcp,
        "launch_deep_link",
        {"uri": "https://example.com/docs", "package_name": "com.android.chrome"},
    )
    assert deep["ok"] is True
    assert deep["package_name"] == "com.android.chrome"

    blocked_scheme = await _call_tool(
        mcp, "launch_deep_link", {"uri": "javascript:alert(1)"}
    )
    assert blocked_scheme["ok"] is False
    assert blocked_scheme["error_code"] == "policy_denied"


@pytest.mark.anyio
async def test_strict_task_mode_gating_and_trace_recording(strict_runtime):
    mcp, runtime = strict_runtime
    denied = await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})
    assert denied["ok"] is False
    assert denied["error_code"] == "policy_denied"

    runtime.policy.set_active_task(
        TaskSession(
            task_id="task-1",
            goal="Open Messages",
            permissions=["app_launch"],
            allowed_packages=["com.google.android.apps.messaging"],
        )
    )
    allowed = await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})
    assert allowed["ok"] is True

    traces = runtime.traces.list_traces(limit=10)
    assert len(traces) == 2
    assert traces[-1]["tool_name"] == "launch_app"
    assert traces[-1]["success"] is True
