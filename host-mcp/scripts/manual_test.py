"""Interactive / CLI manual test runner for Android MCP tools (mock or real ADB)."""

from __future__ import annotations

import argparse
import asyncio
import json
import os
from typing import Any

from android_mcp.config import get_settings
from android_mcp.server import create_server


async def _call(mcp, name: str, args: dict[str, Any] | None = None) -> dict[str, Any]:
    raw = await mcp.call_tool(name, args or {})
    if isinstance(raw, tuple) and len(raw) == 2 and isinstance(raw[1], dict):
        return raw[1]
    contents = raw[0] if isinstance(raw, tuple) else raw
    if isinstance(contents, list) and contents:
        text = getattr(contents[0], "text", None)
        if text:
            return json.loads(text)
    return {"raw": str(raw)}


async def run_set1_smoke(mode: str, launch_target: str | None) -> None:
    os.environ["ANDROID_MCP_MODE"] = mode
    mcp, runtime = create_server(settings=get_settings())
    try:
        print(f"=== Bridge Health ({mode}) ===")
        print(json.dumps(await _call(mcp, "get_bridge_health"), indent=2))

        print("\n=== list_installed_apps (first 5) ===")
        apps_res = await _call(mcp, "list_installed_apps", {"launchable_only": True})
        if apps_res.get("ok"):
            preview = {**apps_res, "apps": apps_res["apps"][:5]}
            print(json.dumps(preview, indent=2))
        else:
            print(json.dumps(apps_res, indent=2))
            return

        print("\n=== resolve_app('messages') ===")
        print(json.dumps(await _call(mcp, "resolve_app", {"alias_or_name": "messages"}), indent=2))

        print("\n=== get_foreground_app ===")
        print(json.dumps(await _call(mcp, "get_foreground_app"), indent=2))

        if launch_target:
            arg_key = "package_name" if "." in launch_target else "alias_or_name"
            print(f"\n=== launch_app({arg_key}={launch_target!r}) ===")
            print(json.dumps(await _call(mcp, "launch_app", {arg_key: launch_target}), indent=2))
            await asyncio.sleep(0.8)
            print("\n=== get_foreground_app (after launch) ===")
            print(json.dumps(await _call(mcp, "get_foreground_app"), indent=2))
    finally:
        close_fn = getattr(runtime.bridge, "close", None)
        if close_fn is not None:
            await close_fn()


async def run_set2_smoke(mode: str) -> None:
    os.environ["ANDROID_MCP_MODE"] = mode
    mcp, runtime = create_server(settings=get_settings())
    try:
        print(f"=== Set 2: get_window_info ({mode}) ===")
        print(json.dumps(await _call(mcp, "get_window_info", {"include_all_windows": True}), indent=2))

        print("\n=== Set 2: get_ui_tree (pruned) ===")
        tree = await _call(mcp, "get_ui_tree", {"raw": False, "max_depth": 6})
        print(
            json.dumps(
                {
                    "ok": tree.get("ok"),
                    "snapshot_id": tree.get("snapshot_id"),
                    "package_name": tree.get("package_name"),
                    "window_title": tree.get("window_title"),
                    "node_count": tree.get("node_count"),
                    "blocked_by_policy": tree.get("blocked_by_policy"),
                    "root": tree.get("root"),
                },
                indent=2,
            )
        )

        print("\n=== Set 2: find_elements (clickable=true) ===")
        found = await _call(mcp, "find_elements", {"clickable": True, "limit": 5})
        print(json.dumps(found, indent=2))

        if found.get("elements"):
            first_el = found["elements"][0]
            el_id = first_el["element_id"]
            snap_id = found["snapshot_id"]
            print(f"\n=== Set 2: get_element_details({el_id}) ===")
            print(
                json.dumps(
                    await _call(mcp, "get_element_details", {"element_id": el_id, "snapshot_id": snap_id}),
                    indent=2,
                )
            )
            print(f"\n=== Set 2: get_available_actions({el_id}) ===")
            print(
                json.dumps(
                    await _call(mcp, "get_available_actions", {"element_id": el_id, "snapshot_id": snap_id}),
                    indent=2,
                )
            )

        print("\n=== Set 2: get_focused_element ===")
        print(json.dumps(await _call(mcp, "get_focused_element"), indent=2))

        print("\n=== Set 2: get_ui_diff ===")
        print(json.dumps(await _call(mcp, "get_ui_diff"), indent=2))
    finally:
        close_fn = getattr(runtime.bridge, "close", None)
        if close_fn is not None:
            await close_fn()


async def run_set3_smoke(mode: str) -> None:
    os.environ["ANDROID_MCP_MODE"] = mode
    mcp, runtime = create_server(settings=get_settings())
    try:
        print(f"=== Set 3: launch_app('messages') ({mode}) ===")
        print(json.dumps(await _call(mcp, "launch_app", {"alias_or_name": "messages"}), indent=2))
        await asyncio.sleep(0.8)

        print("\n=== Set 3: scroll_element(down) ===")
        print(json.dumps(await _call(mcp, "scroll_element", {"direction": "down"}), indent=2))

        print("\n=== Set 3: press_back ===")
        print(json.dumps(await _call(mcp, "press_back"), indent=2))
        await asyncio.sleep(0.4)

        print("\n=== Set 3: press_home ===")
        print(json.dumps(await _call(mcp, "press_home"), indent=2))
    finally:
        close_fn = getattr(runtime.bridge, "close", None)
        if close_fn is not None:
            await close_fn()


async def run_set4_smoke(mode: str) -> None:
    os.environ["ANDROID_MCP_MODE"] = mode
    mcp, runtime = create_server(settings=get_settings())
    try:
        print(f"=== Set 4: subscribe_ui_events ({mode}) ===")
        sub = await _call(mcp, "subscribe_ui_events", {})
        print(json.dumps(sub, indent=2))
        sub_id = sub.get("subscription_id")

        print("\n=== Set 4: launch_app('messages') + wait_for_ui_change ===")
        await _call(mcp, "launch_app", {"alias_or_name": "messages"})
        waited = await _call(
            mcp,
            "wait_for_ui_change",
            {
                "subscription_id": sub_id,
                "package_name": "com.google.android.apps.messaging",
                "timeout_ms": 4000,
                "settle_ms": 250,
            },
        )
        print(json.dumps({**waited, "events": waited.get("events", [])[:5]}, indent=2))

        print("\n=== Set 4: verify_ui_condition ===")
        print(
            json.dumps(
                await _call(
                    mcp,
                    "verify_ui_condition",
                    {"expected_package": "com.google.android.apps.messaging"},
                ),
                indent=2,
            )
        )

        print("\n=== Set 4: press_home + get_action_result ===")
        nav = await _call(mcp, "press_home")
        print(json.dumps(await _call(mcp, "get_action_result", {"action_id": nav.get("action_id")}), indent=2))

        print("\n=== Set 4: get_notification_events ===")
        notifs = await _call(mcp, "get_notification_events", {"limit": 5})
        print(json.dumps(notifs, indent=2))

        print("\n=== Set 4: get_execution_trace (last 5) ===")
        print(json.dumps(await _call(mcp, "get_execution_trace", {"limit": 5}), indent=2))
    finally:
        close_fn = getattr(runtime.bridge, "close", None)
        if close_fn is not None:
            await close_fn()


async def run_set5_smoke(mode: str, contact_query: str) -> None:
    os.environ["ANDROID_MCP_MODE"] = mode
    mcp, runtime = create_server(settings=get_settings())
    try:
        print(f"=== Set 5: search_contacts({contact_query!r}) ({mode}) ===")
        print(json.dumps(await _call(mcp, "search_contacts", {"query": contact_query, "limit": 5}), indent=2))

        print("\n=== Set 5: query_calendar ===")
        print(json.dumps(await _call(mcp, "query_calendar", {"limit": 5}), indent=2))

        print("\n=== Set 5: read_notifications ===")
        print(json.dumps(await _call(mcp, "read_notifications", {"limit": 5}), indent=2))
    finally:
        close_fn = getattr(runtime.bridge, "close", None)
        if close_fn is not None:
            await close_fn()


async def run_set6_smoke(mode: str) -> None:
    os.environ["ANDROID_MCP_MODE"] = mode
    mcp, runtime = create_server(settings=get_settings())
    try:
        print(f"=== Set 6: start_task ({mode}) ===")
        started = await _call(
            mcp,
            "start_task",
            {
                "goal": "Open Settings safely and verify",
                "permissions": ["app_launch", "ui_interact", "navigation"],
                "allowed_packages": ["com.android.settings"],
            },
        )
        print(json.dumps(started, indent=2))
        task_id = started["task"]["task_id"]

        print("\n=== Set 6: execute_action(launch_app settings) ===")
        ex = await _call(
            mcp,
            "execute_action",
            {
                "action_type": "launch_app",
                "params": {"package_name": "com.android.settings"},
                "task_id": task_id,
            },
        )
        print(json.dumps(ex, indent=2))
        await asyncio.sleep(0.8)

        print("\n=== Set 6: check_precondition & pause/resume/cancel ===")
        print(json.dumps(await _call(mcp, "check_precondition", {"expected_package": "com.android.settings"}), indent=2))
        print(json.dumps(await _call(mcp, "pause_task", {"task_id": task_id, "reason": "smoke_check"}), indent=2))
        print(json.dumps(await _call(mcp, "resume_task", {"task_id": task_id}), indent=2))
        print(json.dumps(await _call(mcp, "get_task_status", {"task_id": task_id}), indent=2))
        await _call(mcp, "execute_action", {"action_type": "press_home", "task_id": task_id})
        print(json.dumps(await _call(mcp, "cancel_task", {"task_id": task_id, "reason": "smoke_done"}), indent=2))
    finally:
        close_fn = getattr(runtime.bridge, "close", None)
        if close_fn is not None:
            await close_fn()


async def run_set7_smoke(mode: str, wait_intervention: bool = False) -> None:
    os.environ["ANDROID_MCP_MODE"] = mode
    mcp, runtime = create_server(settings=get_settings())
    try:
        print(f"=== Set 7: get_device_context ({mode}) ===")
        print(json.dumps(await _call(mcp, "get_device_context", {}), indent=2))

        print("\n=== Set 7: inspect_supported_shortcuts ===")
        shortcuts = await _call(mcp, "inspect_supported_shortcuts", {"query": "settings"})
        print(json.dumps({"ok": shortcuts.get("ok"), "count": shortcuts.get("count"), "sample": shortcuts.get("shortcuts", [])[:3]}, indent=2))

        print("\n=== Set 7: run_saved_workflow (open_settings_wifi) ===")
        wf_res = await _call(mcp, "run_saved_workflow", {"workflow_name": "open_settings_wifi"})
        print(json.dumps(wf_res, indent=2))

        print("\n=== Set 7: perform_multi_step_gesture ===")
        gest = await _call(
            mcp,
            "perform_multi_step_gesture",
            {
                "strokes": [
                    {"points": [[540, 1500], [540, 900]], "start_time_ms": 0, "duration_ms": 250}
                ]
            },
        )
        print(json.dumps(gest, indent=2))

        print("\n=== Set 7: request_user_intervention ===")
        iv = await _call(
            mcp,
            "request_user_intervention",
            {
                "reason": "Set 7 verification dialog",
                "instructions": "Smoke check prompt - tap Done or wait briefly.",
                "timeout_ms": 15000,
                "wait_for_completion": wait_intervention,
            },
        )
        print(json.dumps(iv, indent=2))
    finally:
        close_fn = getattr(runtime.bridge, "close", None)
        if close_fn is not None:
            await close_fn()


async def run_repl(mode: str) -> None:
    os.environ["ANDROID_MCP_MODE"] = mode
    mcp, runtime = create_server(settings=get_settings())
    try:
        print(f"Android MCP manual REPL ({mode} mode). Type `<tool_name> <json_args>` or `quit`.")
        print("Example: resolve_app {\"alias_or_name\": \"messages\"}")
        while True:
            try:
                line = input("mcp> ").strip()
            except EOFError:
                break
            if not line or line in {"quit", "exit"}:
                break
            parts = line.split(" ", 1)
            tool_name = parts[0]
            args = json.loads(parts[1]) if len(parts) > 1 else {}
            res = await _call(mcp, tool_name, args)
            print(json.dumps(res, indent=2))
    finally:
        close_fn = getattr(runtime.bridge, "close", None)
        if close_fn is not None:
            await close_fn()


def main() -> None:
    parser = argparse.ArgumentParser(description="Manual tester for Android MCP tools")
    parser.add_argument("--mode", choices=["mock", "adb", "wifi"], default="mock")
    parser.add_argument("--host", default=None, help="Phone IP when using --mode wifi")
    parser.add_argument("--port", type=int, default=None, help="Companion port (default 8765)")
    parser.add_argument("--token", default=None, help="Pairing token shown in Companion App")
    parser.add_argument("--smoke-set1", action="store_true", help="Run Set 1 smoke sequence")
    parser.add_argument("--smoke-set2", action="store_true", help="Run Set 2 UI understanding smoke sequence")
    parser.add_argument("--smoke-set3", action="store_true", help="Run Set 3 touch & navigation smoke sequence")
    parser.add_argument("--smoke-set4", action="store_true", help="Run Set 4 events & observation smoke sequence")
    parser.add_argument("--smoke-set5", action="store_true", help="Run Set 5 native integrations smoke sequence")
    parser.add_argument("--smoke-set6", action="store_true", help="Run Set 6 execution & recovery smoke sequence")
    parser.add_argument("--smoke-set7", action="store_true", help="Run Set 7 advanced controls smoke sequence")
    parser.add_argument("--contact", default="Aditya", help="Contact query for --smoke-set5")
    parser.add_argument("--launch", default="messages", help="App alias or package for smoke test")
    parser.add_argument("--repl", action="store_true", help="Interactive tool REPL")
    args = parser.parse_args()

    if args.host:
        os.environ["ANDROID_MCP_HOST"] = args.host
    if args.port:
        os.environ["ANDROID_MCP_PORT"] = str(args.port)
    if args.token:
        os.environ["ANDROID_MCP_TOKEN"] = args.token

    if args.repl:
        asyncio.run(run_repl(args.mode))
    elif args.smoke_set2:
        asyncio.run(run_set2_smoke(args.mode))
    elif args.smoke_set3:
        asyncio.run(run_set3_smoke(args.mode))
    elif args.smoke_set4:
        asyncio.run(run_set4_smoke(args.mode))
    elif args.smoke_set5:
        asyncio.run(run_set5_smoke(args.mode, args.contact))
    elif args.smoke_set6:
        asyncio.run(run_set6_smoke(args.mode))
    elif args.smoke_set7:
        asyncio.run(run_set7_smoke(args.mode))
    else:
        asyncio.run(run_set1_smoke(args.mode, args.launch))


if __name__ == "__main__":
    main()
