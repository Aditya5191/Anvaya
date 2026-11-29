"""Tests for Set 7: Advanced controls tools."""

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
async def test_perform_multi_step_gesture_and_validation(mock_runtime):
    mcp, _ = mock_runtime

    ok_res = await _call_tool(
        mcp,
        "perform_multi_step_gesture",
        {
            "strokes": [
                {"points": [[400, 1200], [200, 1200]], "start_time_ms": 0, "duration_ms": 250},
                {"points": [[680, 1200], [880, 1200]], "start_time_ms": 0, "duration_ms": 250},
            ]
        },
    )
    assert ok_res["ok"] is True
    assert ok_res["dispatched"] is True

    bad_points = await _call_tool(
        mcp,
        "perform_multi_step_gesture",
        {"strokes": [{"points": [[100, 200]], "start_time_ms": 0, "duration_ms": 200}]},
    )
    assert bad_points["ok"] is False
    assert bad_points["error_code"] == "invalid_argument"


@pytest.mark.anyio
async def test_inspect_supported_shortcuts_and_policy(mock_runtime):
    mcp, _ = mock_runtime

    all_routes = await _call_tool(mcp, "inspect_supported_shortcuts", {})
    assert all_routes["ok"] is True
    assert all_routes["count"] >= 3

    filtered = await _call_tool(
        mcp,
        "inspect_supported_shortcuts",
        {"package_name": "com.whatsapp"},
    )
    assert filtered["ok"] is True
    assert all(s["package_name"] == "com.whatsapp" for s in filtered["shortcuts"])

    denied = await _call_tool(
        mcp,
        "inspect_supported_shortcuts",
        {"package_name": "com.x8bit.bitwarden"},
    )
    assert denied["ok"] is False
    assert denied["error_code"] == "policy_denied"


@pytest.mark.anyio
async def test_run_saved_workflow_bundled_and_variables(mock_runtime):
    mcp, runtime = mock_runtime

    dry = await _call_tool(
        mcp,
        "run_saved_workflow",
        {"workflow_name": "open_settings_wifi", "dry_run": True},
    )
    assert dry["ok"] is True
    assert dry["dry_run"] is True
    assert dry["completed_steps"] == 2

    live = await _call_tool(
        mcp,
        "run_saved_workflow",
        {"workflow_name": "open_settings_wifi"},
    )
    assert live["ok"] is True
    assert live["completed_steps"] == 2
    assert live["steps"][1]["postcondition"]["passed"] is True

    custom_wf = {
        "name": "open_target_app",
        "description": "Parameterized launch workflow",
        "steps": [
            {
                "action_type": "launch_app",
                "params": {"package_name": "{pkg}"},
                "postcondition": {"expected_package": "{pkg}", "state": "present"},
                "stop_on_failure": True,
            }
        ],
    }
    wf_file = runtime.settings.workflows_dir / "open_target_app.json"
    wf_file.parent.mkdir(parents=True, exist_ok=True)
    wf_file.write_text(json.dumps(custom_wf), encoding="utf-8")

    param_run = await _call_tool(
        mcp,
        "run_saved_workflow",
        {"workflow_name": "open_target_app", "variables": {"pkg": "com.whatsapp"}},
    )
    assert param_run["ok"] is True
    assert param_run["completed_steps"] == 1
    assert param_run["steps"][0]["params"]["package_name"] == "com.whatsapp"

    bad_name = await _call_tool(
        mcp,
        "run_saved_workflow",
        {"workflow_name": "../secret"},
    )
    assert bad_name["ok"] is False
    assert bad_name["error_code"] == "invalid_argument"


@pytest.mark.anyio
async def test_get_device_context_and_user_intervention(mock_runtime):
    mcp, runtime = mock_runtime

    ctx = await _call_tool(mcp, "get_device_context", {})
    assert ctx["ok"] is True
    assert ctx["sdk_int"] == 35
    assert ctx["screen_width_px"] == 1080
    assert ctx["accessibility_enabled"] is True

    started = await _call_tool(
        mcp,
        "start_task",
        {"goal": "Test intervention tracking", "allowed_packages": ["com.android.settings"]},
    )
    assert started["ok"] is True
    task_id = started["task"]["task_id"]

    res = await _call_tool(
        mcp,
        "request_user_intervention",
        {
            "reason": "Biometric verification required",
            "instructions": "Confirm fingerprint on phone and tap Done.",
            "timeout_ms": 15000,
            "wait_for_completion": True,
            "task_id": task_id,
        },
    )
    assert res["ok"] is True
    assert res["completed"] is True
    assert runtime.traces.get_task(task_id)["status"] == "active"

    bad = await _call_tool(
        mcp,
        "request_user_intervention",
        {"reason": "   ", "instructions": "Confirm"},
    )
    assert bad["ok"] is False
    assert bad["error_code"] == "invalid_argument"
