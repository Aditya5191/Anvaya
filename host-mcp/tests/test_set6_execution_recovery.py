"""Tests for Set 6: Execution and recovery tools."""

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
async def test_task_lifecycle_pause_resume_cancel(strict_runtime):
    mcp, _ = strict_runtime
    # Blocked package scope rejected
    bad = await _call_tool(
        mcp,
        "start_task",
        {"goal": "Open Bitwarden", "allowed_packages": ["com.x8bit.bitwarden"]},
    )
    assert bad["ok"] is False
    assert bad["error_code"] == "policy_denied"

    started = await _call_tool(
        mcp,
        "start_task",
        {
            "goal": "Open Messages and check UI",
            "permissions": ["app_launch", "ui_interact", "navigation"],
            "allowed_packages": ["com.google.android.apps.messaging"],
            "max_steps": 10,
        },
    )
    assert started["ok"] is True
    task_id = started["task"]["task_id"]

    # Out-of-scope app rejected
    out_of_scope = await _call_tool(
        mcp,
        "execute_action",
        {"action_type": "launch_app", "params": {"package_name": "com.whatsapp"}},
    )
    assert out_of_scope["ok"] is False
    assert out_of_scope["error_code"] == "policy_denied"

    # In-scope action with postcondition succeeds
    launched = await _call_tool(
        mcp,
        "execute_action",
        {
            "action_type": "launch_app",
            "params": {"package_name": "com.google.android.apps.messaging"},
            "postcondition": {"expected_package": "com.google.android.apps.messaging"},
        },
    )
    assert launched["ok"] is True
    assert launched["postcondition_result"]["passed"] is True

    paused = await _call_tool(mcp, "pause_task", {"task_id": task_id, "reason": "user_review"})
    assert paused["ok"] is True
    assert paused["task"]["status"] == "paused"
    assert paused["task"]["checkpoint"]["package_name"] == "com.google.android.apps.messaging"

    # Actions blocked while paused
    blocked_paused = await _call_tool(
        mcp, "execute_action", {"action_type": "press_home"}
    )
    assert blocked_paused["ok"] is False
    assert blocked_paused["error_code"] == "task_not_active"

    resumed = await _call_tool(mcp, "resume_task", {"task_id": task_id})
    assert resumed["ok"] is True
    assert resumed["task"]["status"] == "active"

    status = await _call_tool(mcp, "get_task_status", {"task_id": task_id})
    assert status["ok"] is True
    assert status["has_active_task"] is True

    cancelled = await _call_tool(mcp, "cancel_task", {"task_id": task_id})
    assert cancelled["ok"] is True
    assert cancelled["task"]["status"] == "cancelled"

    cannot_resume = await _call_tool(mcp, "resume_task", {"task_id": task_id})
    assert cannot_resume["ok"] is False


@pytest.mark.anyio
async def test_precondition_postcondition_and_retry_safety(mock_runtime):
    mcp, _ = mock_runtime
    await _call_tool(mcp, "launch_app", {"alias_or_name": "messages"})

    pre_ok = await _call_tool(
        mcp,
        "check_precondition",
        {"expected_package": "com.google.android.apps.messaging", "text": "Alice"},
    )
    assert pre_ok["precondition_met"] is True

    # Safe action: scroll_element can be retried
    scroll_exec = await _call_tool(
        mcp,
        "execute_action",
        {"action_type": "scroll_element", "params": {"direction": "down"}},
    )
    assert scroll_exec["ok"] is True
    retry_ok = await _call_tool(
        mcp, "retry_safe_action", {"action_exec_id": scroll_exec["exec_id"], "max_retries": 2}
    )
    assert retry_ok["ok"] is True

    # Unsafe action: click_element without safe_to_retry=True must be denied retry
    alice = await _call_tool(mcp, "find_elements", {"text": "Alice"})
    click_exec = await _call_tool(
        mcp,
        "execute_action",
        {
            "action_type": "click_element",
            "params": {
                "element_id": alice["elements"][0]["element_id"],
                "snapshot_id": alice["snapshot_id"],
            },
            "safe_to_retry": False,
        },
    )
    assert click_exec["ok"] is True
    retry_denied = await _call_tool(
        mcp, "retry_safe_action", {"action_exec_id": click_exec["exec_id"]}
    )
    assert retry_denied["ok"] is False
    assert retry_denied["error_code"] == "policy_denied"

    post = await _call_tool(
        mcp,
        "verify_postcondition",
        {
            "expected_package": "com.google.android.apps.messaging",
            "action_id": click_exec["action_id"],
        },
    )
    assert post["postcondition_met"] is True
