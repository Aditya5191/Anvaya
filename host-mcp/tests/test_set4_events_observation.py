"""Tests for Set 4: Events and observation tools."""

from __future__ import annotations

import json
import pytest


async def _call_tool(mcp, name: str, arguments: dict | None = None) -> dict:
    raw = await mcp.call_tool(name, arguments or {})
    if isinstance(raw, tuple) and len(raw) == 2 and isinstance(raw[1], dict):
        return raw[1]
    contents = raw[0] if isinstance(raw, tuple) else raw
    if isinstance(contents, list) and contents:
        text = getattr(contents[0], "text", None)
        if text:
            return json.loads(text)
    raise AssertionError(f"Unexpected MCP call_tool return shape for {name}: {raw!r}")


@pytest.mark.anyio
async def test_subscribe_and_wait_for_ui_change(mock_runtime):
    mcp, _ = mock_runtime
    sub = await _call_tool(mcp, "subscribe_ui_events", {})
    assert sub["ok"] is True
    sub_id = sub["subscription_id"]
    assert sub["cursor_seq"] == 0

    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})
    poll = await _call_tool(mcp, "subscribe_ui_events", {"subscription_id": sub_id})
    assert poll["ok"] is True
    assert poll["count"] >= 1
    assert poll["events"][0]["event_type"] == "window_changed"

    # Wait after an action advances cursor
    await _call_tool(mcp, "scroll_element", {"direction": "down"})
    waited = await _call_tool(mcp, "wait_for_ui_change", {"subscription_id": sub_id})
    assert waited["ok"] is True
    assert waited["changed"] is True
    assert waited["events"][0]["event_type"] == "scroll_changed"


@pytest.mark.anyio
async def test_get_notification_events_and_policy_block(mock_runtime):
    mcp, _ = mock_runtime
    notifs = await _call_tool(mcp, "get_notification_events", {"active_only": True})
    assert notifs["ok"] is True
    assert notifs["count"] == 2
    assert notifs["events"][0]["has_reply_action"] is True

    denied = await _call_tool(
        mcp, "get_notification_events", {"package_name": "com.x8bit.bitwarden"}
    )
    assert denied["ok"] is False
    assert denied["error_code"] == "policy_denied"


@pytest.mark.anyio
async def test_get_action_result_and_verify_ui_condition_and_trace(mock_runtime):
    mcp, _ = mock_runtime
    await _call_tool(mcp, "launch_app", {"alias_or_name": "settings"})
    sw = await _call_tool(mcp, "find_elements", {"resource_id": "wifi_switch"})
    click_res = await _call_tool(
        mcp,
        "click_element",
        {"element_id": sw["elements"][0]["element_id"], "snapshot_id": sw["snapshot_id"]},
    )
    obs = await _call_tool(mcp, "get_action_result", {"action_id": click_res["action_id"]})
    assert obs["ok"] is True
    assert obs["dispatched"] is True
    assert obs["ui_changed"] is True
    assert len(obs["observed_events"]) >= 1

    cond_ok = await _call_tool(
        mcp,
        "verify_ui_condition",
        {"expected_package": "com.android.settings", "text": "Wi-Fi", "state": "present"},
    )
    assert cond_ok["ok"] is True
    assert cond_ok["passed"] is True

    cond_fail = await _call_tool(
        mcp,
        "verify_ui_condition",
        {"expected_package": "com.whatsapp"},
    )
    assert cond_fail["ok"] is True
    assert cond_fail["passed"] is False

    trace = await _call_tool(mcp, "get_execution_trace", {"limit": 10})
    assert trace["ok"] is True
    assert trace["count"] >= 4
