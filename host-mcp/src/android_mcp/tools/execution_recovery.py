"""Set 6: Execution and recovery MCP tools."""

from __future__ import annotations

import asyncio
import uuid
from typing import Annotated, Any, Literal
from mcp.server.fastmcp import FastMCP
from pydantic import Field

from android_mcp.models import TaskSession, utc_now_iso
from android_mcp.tools.common import AppRuntime, error_response, handle_bridge_exception
from android_mcp.tools.touch_navigation import _check_foreground_and_capability

SAFE_RETRYABLE_ACTIONS: frozenset[str] = frozenset(
    {
        "launch_app",
        "scroll_element",
        "press_back",
        "press_home",
        "open_recents",
        "open_notifications",
        "open_quick_settings",
        "wait_for_ui_change",
    }
)


async def _eval_condition(runtime: AppRuntime, cond: dict[str, Any]) -> dict[str, Any]:
    verdict = await runtime.bridge.verify_ui_condition(
        expected_package=cond.get("expected_package"),
        text=cond.get("text"),
        content_description=cond.get("content_description"),
        resource_id=cond.get("resource_id"),
        state=cond.get("state", "present"),
        exact=bool(cond.get("exact", False)),
    )
    return verdict.model_dump()


async def _dispatch_typed_action(
    runtime: AppRuntime,
    action_type: str,
    params: dict[str, Any],
) -> dict[str, Any]:
    """Unified typed-action dispatcher shared by execute_action and retry_safe_action."""
    if action_type == "launch_app":
        pkg = params.get("package_name")
        alias = params.get("alias_or_name")
        if not pkg:
            if not alias:
                return error_response("launch_app requires package_name or alias_or_name.", code="invalid_argument")
            matches = await runtime.bridge.resolve_app(str(alias), limit=1)
            if not matches:
                return error_response(f"No installed app matched '{alias}'.", code="app_not_found")
            pkg = matches[0].app.package_name
        dec = runtime.policy.check_package(pkg, capability="app_launch")
        if not dec.allowed:
            return error_response(dec.reason, code="policy_denied", matched_rule=dec.matched_rule)
        res = await runtime.bridge.launch_app(package_name=pkg, activity_name=params.get("activity_name"))
        return res.model_dump()

    if action_type == "launch_deep_link":
        uri = str(params.get("uri", ""))
        pkg = params.get("package_name")
        dec = runtime.policy.check_deep_link(uri, package_name=pkg)
        if not dec.allowed:
            return error_response(dec.reason, code="policy_denied", matched_rule=dec.matched_rule)
        res = await runtime.bridge.launch_deep_link(uri=uri, package_name=pkg, action=params.get("action"))
        return res.model_dump()

    if action_type in {"click_element", "long_click_element"}:
        denied = await _check_foreground_and_capability(runtime, "ui_interact")
        if denied:
            return denied
        el_id = str(params.get("element_id", "")).strip()
        if not el_id:
            return error_response(f"{action_type} requires element_id.", code="invalid_argument")
        fn = runtime.bridge.click_element if action_type == "click_element" else runtime.bridge.long_click_element
        res = await fn(
            el_id,
            snapshot_id=params.get("snapshot_id"),
            fallback_to_ancestor=bool(params.get("fallback_to_ancestor", True)),
        )
        return res.model_dump()

    if action_type == "set_text":
        denied = await _check_foreground_and_capability(runtime, "text_input")
        if denied:
            return denied
        el_id = str(params.get("element_id", "")).strip()
        if not el_id:
            return error_response("set_text requires element_id.", code="invalid_argument")
        res = await runtime.bridge.set_text(
            el_id,
            str(params.get("text", "")),
            snapshot_id=params.get("snapshot_id"),
            clear_first=bool(params.get("clear_first", True)),
            submit=bool(params.get("submit", False)),
        )
        return res.model_dump()

    if action_type == "scroll_element":
        denied = await _check_foreground_and_capability(runtime, "ui_interact")
        if denied:
            return denied
        res = await runtime.bridge.scroll_element(
            element_id=params.get("element_id"),
            direction=str(params.get("direction", "down")),
            snapshot_id=params.get("snapshot_id"),
        )
        return res.model_dump()

    if action_type == "tap_coordinates":
        denied = await _check_foreground_and_capability(runtime, "ui_interact")
        if denied:
            return denied
        res = await runtime.bridge.tap_coordinates(int(params["x"]), int(params["y"]))
        return res.model_dump()

    if action_type == "swipe":
        denied = await _check_foreground_and_capability(runtime, "ui_interact")
        if denied:
            return denied
        res = await runtime.bridge.swipe(
            int(params["start_x"]),
            int(params["start_y"]),
            int(params["end_x"]),
            int(params["end_y"]),
            duration_ms=int(params.get("duration_ms", 300)),
        )
        return res.model_dump()

    global_map = {
        "press_back": "back",
        "press_home": "home",
        "open_recents": "recents",
        "open_notifications": "notifications",
        "open_quick_settings": "quick_settings",
    }
    if action_type in global_map:
        cap = runtime.policy.check_capability("navigation", mutating=True)
        if not cap.allowed:
            return error_response(cap.reason, code="policy_denied", matched_rule=cap.matched_rule)
        res = await runtime.bridge.global_action(global_map[action_type])
        return res.model_dump()

    if action_type == "wait_for_ui_change":
        batch = await runtime.bridge.wait_for_ui_change(
            since_seq=params.get("since_seq"),
            event_types=params.get("event_types"),
            package_name=params.get("package_name"),
            timeout_ms=int(params.get("timeout_ms", 3000)),
            settle_ms=int(params.get("settle_ms", 200)),
        )
        return {"ok": True, "changed": len(batch.events) > 0, **batch.model_dump()}

    return error_response(f"Unsupported typed action_type '{action_type}'.", code="invalid_argument")


def register_execution_recovery_tools(mcp: FastMCP, runtime: AppRuntime) -> None:
    """Register Set 6 (Execution and recovery) tools on the FastMCP server."""

    @mcp.tool()
    async def start_task(
        goal: Annotated[str, Field(description="Human-readable goal of the task, e.g. 'Send selfie to Aditya in WhatsApp'.")],
        permissions: Annotated[
            list[str] | None,
            Field(description="Optional allowed capabilities list, e.g. ['app_launch','ui_interact','text_input','navigation','touch_gesture','deep_link'] or ['*']. Defaults to ['*']."),
        ] = None,
        allowed_packages: Annotated[
            list[str] | None,
            Field(description="Optional package allowlist for this task, e.g. ['com.whatsapp', 'com.motorola.camera3']. Blocked security/payment packages are always rejected."),
        ] = None,
        max_steps: Annotated[int, Field(description="Maximum execute_action steps permitted before failing the task (default 50).")] = 50,
    ) -> dict[str, Any]:
        """Start a SQLite-persisted scoped task with goal, capability permissions, package allowlist, and step budget. Returns task_id."""
        req = {
            "goal": goal,
            "permissions": permissions,
            "allowed_packages": allowed_packages,
            "max_steps": max_steps,
        }
        if not goal.strip():
            res = error_response("Task goal must not be empty.", code="invalid_argument")
            runtime.record(tool_name="start_task", request_payload=req, response_payload=res, success=False)
            return res

        blocked_requested = [
            p for p in (allowed_packages or []) if p in runtime.policy.blocked_packages
        ]
        if blocked_requested:
            res = error_response(
                f"Cannot grant task scope to blocked packages: {blocked_requested}",
                code="policy_denied",
                matched_rule="blocked_package",
            )
            runtime.record(tool_name="start_task", request_payload=req, response_payload=res, success=False)
            return res

        task_id = f"task_{uuid.uuid4().hex[:10]}"
        eff_perms = permissions if permissions is not None else ["*"]
        eff_pkgs = allowed_packages if allowed_packages is not None else []
        session = TaskSession(
            task_id=task_id,
            goal=goal.strip(),
            permissions=eff_perms,
            allowed_packages=eff_pkgs,
            status="active",
        )
        runtime.policy.set_active_task(session)
        stored = runtime.traces.save_task(
            task_id=task_id,
            goal=session.goal,
            permissions=eff_perms,
            allowed_packages=eff_pkgs,
            status="active",
            max_steps=max(1, max_steps),
        )
        res = {"ok": True, "task": stored}
        runtime.record(tool_name="start_task", request_payload=req, response_payload=res, success=True)
        return res

    @mcp.tool()
    async def check_precondition(
        expected_package: str | None = None,
        text: str | None = None,
        content_description: str | None = None,
        resource_id: str | None = None,
        state: Literal["present", "absent", "enabled", "focused", "checked"] = "present",
        exact: bool = False,
    ) -> dict[str, Any]:
        """Check that the expected app and screen are active."""
        req = {
            "expected_package": expected_package,
            "text": text,
            "content_description": content_description,
            "resource_id": resource_id,
            "state": state,
            "exact": exact,
        }
        if not any([expected_package, text, content_description, resource_id]):
            res = error_response(
                "Provide expected_package and/or an element selector.", code="invalid_argument"
            )
            runtime.record(tool_name="check_precondition", request_payload=req, response_payload=res, success=False)
            return res
        try:
            verdict = await _eval_condition(runtime, req)
            res = {**verdict, "precondition_met": verdict["passed"]}
            runtime.record(tool_name="check_precondition", request_payload=req, response_payload=res, success=verdict["passed"])
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="check_precondition", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def verify_postcondition(
        expected_package: str | None = None,
        text: str | None = None,
        content_description: str | None = None,
        resource_id: str | None = None,
        state: Literal["present", "absent", "enabled", "focused", "checked"] = "present",
        exact: bool = False,
        action_id: str | None = None,
    ) -> dict[str, Any]:
        """Check whether the requested state change occurred."""
        req = {
            "expected_package": expected_package,
            "text": text,
            "content_description": content_description,
            "resource_id": resource_id,
            "state": state,
            "exact": exact,
            "action_id": action_id,
        }
        if not any([expected_package, text, content_description, resource_id, action_id]):
            res = error_response(
                "Provide expected_package, element selector, or action_id.", code="invalid_argument"
            )
            runtime.record(tool_name="verify_postcondition", request_payload=req, response_payload=res, success=False)
            return res
        try:
            ui_verdict = (
                await _eval_condition(runtime, req)
                if any([expected_package, text, content_description, resource_id])
                else {"passed": True, "checks": []}
            )
            action_obs = (
                (await runtime.bridge.get_action_result(action_id=action_id)).model_dump()
                if action_id
                else None
            )
            passed = bool(ui_verdict.get("passed", True)) and (
                True if action_obs is None else bool(action_obs.get("dispatched"))
            )
            res = {
                "ok": True,
                "postcondition_met": passed,
                "ui_check": ui_verdict,
                "action_observation": action_obs,
            }
            runtime.record(tool_name="verify_postcondition", request_payload=req, response_payload=res, success=passed)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="verify_postcondition", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def execute_action(
        action_type: Annotated[
            Literal[
                "launch_app",
                "launch_deep_link",
                "click_element",
                "long_click_element",
                "set_text",
                "scroll_element",
                "tap_coordinates",
                "swipe",
                "press_back",
                "press_home",
                "open_recents",
                "open_notifications",
                "open_quick_settings",
                "wait_for_ui_change",
            ],
            Field(description="Typed action name to dispatch."),
        ],
        params: Annotated[
            dict[str, Any] | None,
            Field(description="Action parameters matching action_type, e.g. {'package_name': 'com.android.settings'} for launch_app, {'element_id': 'el_1', 'snapshot_id': 'snap_2'} for click_element, {'element_id': 'el_2', 'text': 'hello', 'submit': True} for set_text, or {'element_id': 'el_3', 'direction': 'down'} for scroll_element."),
        ] = None,
        precondition: Annotated[
            dict[str, Any] | None,
            Field(description="Optional UI condition checked BEFORE dispatch: {'expected_package': str, 'text': str, 'content_description': str, 'resource_id': str, 'state': 'present|absent|enabled|focused|checked', 'exact': bool}."),
        ] = None,
        postcondition: Annotated[
            dict[str, Any] | None,
            Field(description="Optional UI condition checked AFTER dispatch (same keys as precondition)."),
        ] = None,
        task_id: Annotated[str | None, Field(description="Optional persisted task_id from start_task() (defaults to current active task if set).")] = None,
        safe_to_retry: Annotated[bool, Field(description="Set True ONLY if retrying click_element/set_text/tap_coordinates is idempotent; required before retry_safe_action() will retry mutating UI actions.")] = False,
    ) -> dict[str, Any]:
        """Validate optional precondition, dispatch a typed action, check optional postcondition, and record action_exec_id in SQLite."""
        p = params or {}
        req = {
            "action_type": action_type,
            "params": p,
            "precondition": precondition,
            "postcondition": postcondition,
            "task_id": task_id,
            "safe_to_retry": safe_to_retry,
        }
        active = runtime.policy.active_task
        eff_task_id = task_id or (active.task_id if active else None)
        if eff_task_id:
            task_rec = runtime.traces.get_task(eff_task_id)
            if task_rec is None:
                res = error_response(f"Unknown task_id '{eff_task_id}'.", code="not_found")
                runtime.record(tool_name="execute_action", request_payload=req, response_payload=res, success=False)
                return res
            if task_rec["status"] != "active":
                res = error_response(
                    f"Task '{eff_task_id}' is '{task_rec['status']}' and cannot execute actions.",
                    code="task_not_active",
                )
                runtime.record(tool_name="execute_action", request_payload=req, response_payload=res, success=False)
                return res
            if task_rec["steps_executed"] >= task_rec["max_steps"]:
                runtime.traces.update_task_state(
                    eff_task_id,
                    status="failed",
                    failure_reason=f"Exceeded max_steps ({task_rec['max_steps']})",
                )
                res = error_response(
                    f"Task '{eff_task_id}' reached max_steps ({task_rec['max_steps']}).",
                    code="max_steps_exceeded",
                )
                runtime.record(tool_name="execute_action", request_payload=req, response_payload=res, success=False)
                return res

        exec_id = f"exec_{uuid.uuid4().hex[:10]}"
        is_safe = safe_to_retry or (action_type in SAFE_RETRYABLE_ACTIONS)
        try:
            if precondition:
                pre_res = await _eval_condition(runtime, precondition)
                if not pre_res["passed"]:
                    res = error_response(
                        pre_res.get("reason") or "Precondition check failed.",
                        code="precondition_failed",
                        exec_id=exec_id,
                        precondition_result=pre_res,
                    )
                    runtime.traces.record_task_action(
                        exec_id=exec_id,
                        task_id=eff_task_id,
                        action_type=action_type,
                        params=runtime.policy.sanitize_payload(p),  # type: ignore[arg-type]
                        safe_to_retry=is_safe,
                        precondition=precondition,
                        postcondition=postcondition,
                        result=res,
                        success=False,
                    )
                    runtime.record(tool_name="execute_action", request_payload=req, response_payload=res, success=False)
                    return res

            dispatch_res = await _dispatch_typed_action(runtime, action_type, p)
            post_res = None
            overall_ok = bool(dispatch_res.get("ok"))
            if overall_ok and postcondition:
                post_res = await _eval_condition(runtime, postcondition)
                if not post_res["passed"]:
                    overall_ok = False
                    dispatch_res = {
                        **dispatch_res,
                        "ok": False,
                        "error_code": "postcondition_failed",
                        "error": post_res.get("reason") or "Postcondition check failed.",
                    }

            full_res = {
                **dispatch_res,
                "exec_id": exec_id,
                "action_type": action_type,
                "safe_to_retry": is_safe,
                "postcondition_result": post_res,
            }
            runtime.traces.record_task_action(
                exec_id=exec_id,
                task_id=eff_task_id,
                action_type=action_type,
                params=runtime.policy.sanitize_payload(p),  # type: ignore[arg-type]
                safe_to_retry=is_safe,
                precondition=precondition,
                postcondition=postcondition,
                result=runtime.policy.sanitize_payload(full_res),  # type: ignore[arg-type]
                success=overall_ok,
            )
            if eff_task_id:
                task_rec = runtime.traces.get_task(eff_task_id)
                if task_rec:
                    runtime.traces.update_task_state(
                        eff_task_id,
                        steps_executed=task_rec["steps_executed"] + 1,
                        failure_reason=None if overall_ok else full_res.get("error") or full_res.get("message"),
                    )
            runtime.record(tool_name="execute_action", request_payload=req, response_payload=full_res, success=overall_ok)
            return full_res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="execute_action", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def retry_safe_action(
        action_exec_id: Annotated[str | None, Field(description="The exec_id returned by a previous execute_action() call.") ] = None,
        max_retries: Annotated[int, Field(description="Maximum attempts (clamped 1..5).")] = 2,
        backoff_ms: Annotated[int, Field(description="Delay in milliseconds between attempts (clamped <= 5000).")] = 300,
    ) -> dict[str, Any]:
        """Safely retry a previously recorded execute_action(). Automatically permits idempotent actions (launch_app, scroll_element, global navigation, wait_for_ui_change) and refuses click/set_text/tap retries unless safe_to_retry=True was set."""
        req = {
            "action_exec_id": action_exec_id,
            "max_retries": max_retries,
            "backoff_ms": backoff_ms,
        }
        record = runtime.traces.get_task_action(action_exec_id)
        if record is None:
            res = error_response(
                f"No recorded action found for exec_id='{action_exec_id}'.",
                code="not_found",
            )
            runtime.record(tool_name="retry_safe_action", request_payload=req, response_payload=res, success=False)
            return res

        if record["task_id"]:
            task_rec = runtime.traces.get_task(record["task_id"])
            if task_rec and task_rec["status"] != "active":
                res = error_response(
                    f"Task '{record['task_id']}' is '{task_rec['status']}'; cannot retry.",
                    code="task_not_active",
                )
                runtime.record(tool_name="retry_safe_action", request_payload=req, response_payload=res, success=False)
                return res

        is_safe = record["safe_to_retry"] or (record["action_type"] in SAFE_RETRYABLE_ACTIONS)
        if not is_safe:
            res = error_response(
                f"Action '{record['action_type']}' ({record['exec_id']}) is not marked safe_to_retry; refusing blind retry.",
                code="policy_denied",
                matched_rule="unsafe_retry_blocked",
            )
            runtime.record(tool_name="retry_safe_action", request_payload=req, response_payload=res, success=False)
            return res

        attempts = max(1, min(max_retries, 5))
        last_res: dict[str, Any] = {}
        try:
            for idx in range(attempts):
                if idx > 0 and backoff_ms > 0:
                    await asyncio.sleep(min(backoff_ms, 5000) / 1000.0)
                last_res = await _dispatch_typed_action(
                    runtime, record["action_type"], record["params"]
                )
                ok = bool(last_res.get("ok"))
                if ok and record["postcondition"]:
                    post = await _eval_condition(runtime, record["postcondition"])
                    ok = bool(post["passed"])
                    last_res["postcondition_result"] = post
                runtime.traces.update_task_action_retry(
                    record["exec_id"],
                    result=runtime.policy.sanitize_payload(last_res),  # type: ignore[arg-type]
                    success=ok,
                )
                if ok:
                    out = {
                        "ok": True,
                        "exec_id": record["exec_id"],
                        "action_type": record["action_type"],
                        "attempts_used": idx + 1,
                        "result": last_res,
                    }
                    runtime.record(tool_name="retry_safe_action", request_payload=req, response_payload=out, success=True)
                    return out

            out = error_response(
                f"Action '{record['exec_id']}' still failed after {attempts} retry attempt(s).",
                code="retry_exhausted",
                exec_id=record["exec_id"],
                last_result=last_res,
            )
            runtime.record(tool_name="retry_safe_action", request_payload=req, response_payload=out, success=False)
            return out
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="retry_safe_action", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def pause_task(
        task_id: str | None = None,
        reason: str = "paused_by_user",
    ) -> dict[str, Any]:
        """Pause an ongoing workflow and save a checkpoint."""
        active = runtime.policy.active_task
        eff_id = task_id or (active.task_id if active else None)
        req = {"task_id": eff_id, "reason": reason}
        if not eff_id:
            res = error_response("No active task to pause.", code="not_found")
            runtime.record(tool_name="pause_task", request_payload=req, response_payload=res, success=False)
            return res
        rec = runtime.traces.get_task(eff_id)
        if rec is None:
            res = error_response(f"Task '{eff_id}' not found.", code="not_found")
            runtime.record(tool_name="pause_task", request_payload=req, response_payload=res, success=False)
            return res

        fg = await runtime.bridge.get_foreground_app()
        checkpoint = {
            "paused_at": utc_now_iso(),
            "reason": reason,
            "package_name": fg.package_name,
            "activity_name": fg.activity_name,
            "steps_executed": rec["steps_executed"],
        }
        updated = runtime.traces.update_task_state(
            eff_id, status="paused", checkpoint=checkpoint, failure_reason=reason
        )
        if active and active.task_id == eff_id:
            active.status = "paused"
        res = {"ok": True, "task": updated}
        runtime.record(tool_name="pause_task", request_payload=req, response_payload=res, success=True)
        return res

    @mcp.tool()
    async def resume_task(
        task_id: str | None = None,
        verify_checkpoint: bool = True,
    ) -> dict[str, Any]:
        """Resume from a validated checkpoint."""
        active = runtime.policy.active_task
        eff_id = task_id or (active.task_id if active else None)
        req = {"task_id": eff_id, "verify_checkpoint": verify_checkpoint}
        if not eff_id:
            res = error_response("Provide task_id to resume.", code="invalid_argument")
            runtime.record(tool_name="resume_task", request_payload=req, response_payload=res, success=False)
            return res
        rec = runtime.traces.get_task(eff_id)
        if rec is None:
            res = error_response(f"Task '{eff_id}' not found.", code="not_found")
            runtime.record(tool_name="resume_task", request_payload=req, response_payload=res, success=False)
            return res
        if rec["status"] == "cancelled":
            res = error_response(f"Task '{eff_id}' was cancelled and cannot resume.", code="invalid_state")
            runtime.record(tool_name="resume_task", request_payload=req, response_payload=res, success=False)
            return res

        fg = await runtime.bridge.get_foreground_app()
        if verify_checkpoint and fg.package_name:
            if fg.package_name in runtime.policy.blocked_packages:
                res = error_response(
                    f"Cannot resume while blocked package '{fg.package_name}' is in foreground.",
                    code="policy_denied",
                    requires_intervention=True,
                )
                runtime.record(tool_name="resume_task", request_payload=req, response_payload=res, success=False)
                return res

        updated = runtime.traces.update_task_state(eff_id, status="active", failure_reason="")
        runtime.policy.set_active_task(
            TaskSession(
                task_id=eff_id,
                goal=rec["goal"],
                permissions=rec["permissions"],
                allowed_packages=rec["allowed_packages"],
                status="active",
            )
        )
        res = {"ok": True, "resumed_foreground": fg.model_dump(), "task": updated}
        runtime.record(tool_name="resume_task", request_payload=req, response_payload=res, success=True)
        return res

    @mcp.tool()
    async def cancel_task(
        task_id: str | None = None,
        reason: str = "cancelled_by_user",
    ) -> dict[str, Any]:
        """Stop pending actions and release control."""
        active = runtime.policy.active_task
        eff_id = task_id or (active.task_id if active else None)
        req = {"task_id": eff_id, "reason": reason}
        if not eff_id:
            res = error_response("No active task to cancel.", code="not_found")
            runtime.record(tool_name="cancel_task", request_payload=req, response_payload=res, success=False)
            return res
        rec = runtime.traces.get_task(eff_id)
        if rec is None:
            res = error_response(f"Task '{eff_id}' not found.", code="not_found")
            runtime.record(tool_name="cancel_task", request_payload=req, response_payload=res, success=False)
            return res

        updated = runtime.traces.update_task_state(
            eff_id, status="cancelled", failure_reason=reason
        )
        if active and active.task_id == eff_id:
            runtime.policy.set_active_task(None)
        res = {"ok": True, "task": updated}
        runtime.record(tool_name="cancel_task", request_payload=req, response_payload=res, success=True)
        return res

    @mcp.tool()
    async def get_task_status(task_id: str | None = None) -> dict[str, Any]:
        """Return current state, progress and failure reason."""
        active = runtime.policy.active_task
        eff_id = task_id or (active.task_id if active else None)
        if not eff_id:
            return {
                "ok": True,
                "has_active_task": False,
                "task": None,
            }
        rec = runtime.traces.get_task(eff_id)
        if rec is None:
            return error_response(f"Task '{eff_id}' not found.", code="not_found")
        return {
            "ok": True,
            "has_active_task": rec["status"] == "active",
            "task": rec,
        }
