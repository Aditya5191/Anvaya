"""Tests for Set 3: Touch and navigation tools."""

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
async def test_click_element_and_ancestor_fallback(mock_runtime):
    mcp, _ = mock_runtime
    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})

    # TextView "Alice" is not clickable directly, but its parent row container IS clickable
    alice = await _call_tool(mcp, "find_elements", {"text": "Alice"})
    alice_id = alice["elements"][0]["element_id"]
    snap_id = alice["snapshot_id"]

    clicked = await _call_tool(
        mcp,
        "click_element",
        {"element_id": alice_id, "snapshot_id": snap_id, "fallback_to_ancestor": True},
    )
    assert clicked["ok"] is True
    assert clicked["resolved_element_id"] != alice_id

    no_fallback = await _call_tool(
        mcp,
        "click_element",
        {"element_id": alice_id, "snapshot_id": snap_id, "fallback_to_ancestor": False},
    )
    assert no_fallback["ok"] is False


@pytest.mark.anyio
async def test_long_click_and_set_text_and_password_trace_sanitization(mock_runtime):
    mcp, runtime = mock_runtime
    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})

    alice = await _call_tool(mcp, "find_elements", {"text": "Alice"})
    lc = await _call_tool(
        mcp,
        "long_click_element",
        {"element_id": alice["elements"][0]["element_id"], "snapshot_id": alice["snapshot_id"]},
    )
    assert lc["ok"] is True

    search = await _call_tool(mcp, "find_elements", {"resource_id": "search_box"})
    typed = await _call_tool(
        mcp,
        "set_text",
        {
            "element_id": search["elements"][0]["element_id"],
            "snapshot_id": search["snapshot_id"],
            "text": "hello",
            "submit": True,
        },
    )
    assert typed["ok"] is True
    assert typed["details"]["submitted"] is True

    # Open Settings and verify password set_text redacts text in SQLite trace
    await _call_tool(mcp, "open_app_settings", {"package_name": "com.whatsapp"})
    pin_box = await _call_tool(mcp, "find_elements", {"resource_id": "admin_pin"})
    pin_res = await _call_tool(
        mcp,
        "set_text",
        {
            "element_id": pin_box["elements"][0]["element_id"],
            "snapshot_id": pin_box["snapshot_id"],
            "text": "998877",
        },
    )
    assert pin_res["ok"] is True
    traces = runtime.traces.list_traces(limit=5)
    assert traces[-1]["tool_name"] == "set_text"
    assert traces[-1]["request"]["text"] == "[REDACTED_PASSWORD]"


@pytest.mark.anyio
async def test_scroll_tap_swipe_and_global_actions(mock_runtime):
    mcp, _ = mock_runtime
    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})

    scrolled = await _call_tool(mcp, "scroll_element", {"direction": "down"})
    assert scrolled["ok"] is True

    tap_ok = await _call_tool(mcp, "tap_coordinates", {"x": 300, "y": 500})
    assert tap_ok["ok"] is True

    tap_oob = await _call_tool(mcp, "tap_coordinates", {"x": 5000, "y": 500})
    assert tap_oob["ok"] is False

    swipe_ok = await _call_tool(
        mcp, "swipe", {"start_x": 500, "start_y": 1500, "end_x": 500, "end_y": 400, "duration_ms": 300}
    )
    assert swipe_ok["ok"] is True

    assert (await _call_tool(mcp, "open_notifications"))["ok"] is True
    assert (await _call_tool(mcp, "open_quick_settings"))["ok"] is True
    assert (await _call_tool(mcp, "open_recents"))["ok"] is True
    assert (await _call_tool(mcp, "press_back"))["ok"] is True
    assert (await _call_tool(mcp, "press_home"))["ok"] is True
    fg = await _call_tool(mcp, "get_foreground_app")
    assert fg["package_name"] == "com.google.android.apps.nexuslauncher"
