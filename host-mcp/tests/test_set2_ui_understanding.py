"""Tests for Set 2: UI understanding tools (no screenshots)."""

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
async def test_get_ui_tree_pruning_vs_raw(mock_runtime):
    mcp, _ = mock_runtime
    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})

    pruned = await _call_tool(mcp, "get_ui_tree", {"raw": False})
    raw = await _call_tool(mcp, "get_ui_tree", {"raw": True, "include_invisible": True})

    assert pruned["ok"] is True
    assert pruned["package_name"] == "com.google.android.apps.messaging"
    assert pruned["node_count"] < raw["node_count"]


@pytest.mark.anyio
async def test_find_elements_and_details_and_actions(mock_runtime):
    mcp, _ = mock_runtime
    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})

    found = await _call_tool(mcp, "find_elements", {"text": "Start chat", "clickable": True})
    assert found["ok"] is True
    assert found["count"] == 1
    el_id = found["elements"][0]["element_id"]
    snap_id = found["snapshot_id"]

    details = await _call_tool(
        mcp, "get_element_details", {"element_id": el_id, "snapshot_id": snap_id}
    )
    assert details["ok"] is True
    assert details["element"]["text"] == "Start chat"
    assert details["parent"] is not None

    actions = await _call_tool(
        mcp, "get_available_actions", {"element_id": el_id, "snapshot_id": snap_id}
    )
    assert actions["ok"] is True
    action_names = {a["name"] for a in actions["actions"]}
    assert "click" in action_names


@pytest.mark.anyio
async def test_focused_element_and_window_info(mock_runtime):
    mcp, _ = mock_runtime
    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})

    focused = await _call_tool(mcp, "get_focused_element")
    assert focused["ok"] is True
    assert focused["focus_type"] == "input"
    assert focused["focused_element"]["editable"] is True

    windows = await _call_tool(mcp, "get_window_info", {"include_all_windows": True})
    assert windows["ok"] is True
    assert windows["active_window"]["package_name"] == "com.google.android.apps.messaging"
    assert len(windows["windows"]) >= 3


@pytest.mark.anyio
async def test_ui_diff_and_password_redaction(mock_runtime):
    mcp, _ = mock_runtime
    snap1 = await _call_tool(mcp, "get_ui_tree")

    await _call_tool(mcp, "open_app_settings", {"package_name": "com.whatsapp"})
    snap2 = await _call_tool(mcp, "get_ui_tree")

    # Password field must remain redacted
    pwd_res = await _call_tool(
        mcp,
        "find_elements",
        {"resource_id": "admin_pin", "snapshot_id": snap2["snapshot_id"]},
    )
    assert pwd_res["elements"][0]["text"] == "[REDACTED_PASSWORD]"
    assert pwd_res["elements"][0]["is_password"] is True

    diff = await _call_tool(
        mcp,
        "get_ui_diff",
        {
            "from_snapshot_id": snap1["snapshot_id"],
            "to_snapshot_id": snap2["snapshot_id"],
        },
    )
    assert diff["ok"] is True
    assert diff["window_changed"] is True
    assert diff["to_package"] == "com.android.settings"
    assert len(diff["added"]) == snap2["node_count"]
    assert len(diff["removed"]) == snap1["node_count"]


@pytest.mark.anyio
async def test_ui_diff_preserves_duplicate_resource_ids_across_rows(mock_runtime):
    mcp, _ = mock_runtime
    snap1 = await _call_tool(mcp, "get_ui_tree")
    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})
    snap2 = await _call_tool(mcp, "get_ui_tree")

    diff = await _call_tool(
        mcp,
        "get_ui_diff",
        {"from_snapshot_id": snap1["snapshot_id"], "to_snapshot_id": snap2["snapshot_id"]},
    )
    assert diff["window_changed"] is True
    assert len(diff["added"]) == snap2["node_count"]


@pytest.mark.anyio
async def test_wait_for_element_present_and_timeout(mock_runtime):
    mcp, _ = mock_runtime
    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})

    hit = await _call_tool(
        mcp,
        "wait_for_element",
        {"text": "Alice", "state": "present", "timeout_ms": 500},
    )
    assert hit["ok"] is True
    assert hit["matched"] is True

    miss = await _call_tool(
        mcp,
        "wait_for_element",
        {"text": "NonExistentButton", "state": "present", "timeout_ms": 150, "poll_interval_ms": 50},
    )
    assert miss["ok"] is False
    assert miss["error_code"] == "timeout"
