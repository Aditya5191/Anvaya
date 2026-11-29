"""Set 7: Advanced controls MCP tools."""

from __future__ import annotations

import json
from pathlib import Path
import re
from typing import Annotated, Any
from mcp.server.fastmcp import FastMCP
from pydantic import Field, ValidationError

from android_mcp.models import GestureStroke, SavedWorkflow
from android_mcp.tools.common import AppRuntime, error_response, handle_bridge_exception
from android_mcp.tools.execution_recovery import _dispatch_typed_action, _eval_condition
from android_mcp.tools.touch_navigation import _check_foreground_and_capability

_WORKFLOW_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")
_VAR_PLACEHOLDER_RE = re.compile(r"\{([A-Za-z0-9_]+)\}")


def _substitute_variables(value: Any, variables: dict[str, str]) -> Any:
    if isinstance(value, str):
        if not variables:
            return value
        return _VAR_PLACEHOLDER_RE.sub(
            lambda m: str(variables[m.group(1)]) if m.group(1) in variables else m.group(0),
            value,
        )
    if isinstance(value, list):
        return [_substitute_variables(item, variables) for item in value]
    if isinstance(value, dict):
        return {k: _substitute_variables(v, variables) for k, v in value.items()}
    return value


def _resolve_workflow_path(runtime: AppRuntime, workflow_name: str) -> tuple[Path | None, str | None]:
    raw = workflow_name.strip()
    if raw.endswith(".json"):
        raw = raw[:-5]
    if not _WORKFLOW_NAME_RE.match(raw):
        return None, (
            "Invalid workflow_name. Use 1-64 alphanumeric characters, hyphens, or underscores."
        )
    user_path = runtime.settings.workflows_dir / f"{raw}.json"
    if user_path.is_file():
        return user_path, None
    bundled_path = Path(__file__).resolve().parents[3] / "workflows" / f"{raw}.json"
    if bundled_path.is_file():
        return bundled_path, None
    return None, f"Saved workflow '{raw}' not found in {runtime.settings.workflows_dir}."


def register_advanced_controls_tools(mcp: FastMCP, runtime: AppRuntime) -> None:
    """Register Set 7 tools on FastMCP."""

    @mcp.tool()
    async def perform_multi_step_gesture(
        strokes: Annotated[
            list[dict[str, Any]],
            Field(description="List of 1-10 gesture strokes within screen bounds (check get_device_context() for screen_width_px/screen_height_px). Each item: {'points': [[x1, y1], [x2, y2], ...], 'start_time_ms': 0, 'duration_ms': 300}."),
        ],
    ) -> dict[str, Any]:
        """Execute a bounded multi-stroke touch gesture (e.g., pinch/zoom or multi-segment drag) via AccessibilityService."""
        req = {"strokes": strokes}
        try:
            denied = await _check_foreground_and_capability(runtime, "touch_gesture")
            if denied:
                runtime.record(
                    tool_name="perform_multi_step_gesture",
                    request_payload=req,
                    response_payload=denied,
                    success=False,
                )
                return denied

            if not strokes or len(strokes) > 10:
                err = error_response("Provide between 1 and 10 gesture strokes.", code="invalid_argument")
                runtime.record(
                    tool_name="perform_multi_step_gesture",
                    request_payload=req,
                    response_payload=err,
                    success=False,
                )
                return err

            parsed: list[GestureStroke] = []
            for idx, item in enumerate(strokes):
                try:
                    stroke = GestureStroke.model_validate(item)
                except ValidationError as exc:
                    err = error_response(
                        f"Invalid gesture stroke at index {idx}: {exc.errors()[0].get('msg', 'validation error')}",
                        code="invalid_argument",
                    )
                    runtime.record(
                        tool_name="perform_multi_step_gesture",
                        request_payload=req,
                        response_payload=err,
                        success=False,
                    )
                    return err
                if len(stroke.points) < 2:
                    err = error_response(
                        f"Stroke {idx} requires at least 2 [x, y] points.",
                        code="invalid_argument",
                    )
                    runtime.record(
                        tool_name="perform_multi_step_gesture",
                        request_payload=req,
                        response_payload=err,
                        success=False,
                    )
                    return err
                parsed.append(stroke)

            result = await runtime.bridge.perform_multi_step_gesture(parsed)
            payload = result.model_dump()
            runtime.record(
                tool_name="perform_multi_step_gesture",
                request_payload=req,
                response_payload=payload,
                success=result.ok,
            )
            return payload
        except Exception as exc:
            err = handle_bridge_exception(exc)
            runtime.record(
                tool_name="perform_multi_step_gesture",
                request_payload=req,
                response_payload=err,
                success=False,
            )
            return err

    @mcp.tool()
    async def inspect_supported_shortcuts(
        package_name: str | None = None,
        query: str | None = None,
    ) -> dict[str, Any]:
        """Discover launcher shortcuts and supported deep-link/view intent routes for apps."""
        req = {"package_name": package_name, "query": query}
        try:
            if package_name:
                dec = runtime.policy.check_package(package_name, capability="app_launch")
                if not dec.allowed:
                    err = error_response(dec.reason, code="policy_denied", matched_rule=dec.matched_rule)
                    runtime.record(
                        tool_name="inspect_supported_shortcuts",
                        request_payload=req,
                        response_payload=err,
                        success=False,
                    )
                    return err

            routes = await runtime.bridge.inspect_supported_shortcuts(
                package_name=package_name,
                query=query,
            )
            visible_routes = [
                r.model_dump()
                for r in routes
                if runtime.policy.check_package(r.package_name, capability="app_launch").allowed
            ]
            payload = {
                "ok": True,
                "count": len(visible_routes),
                "shortcuts": visible_routes,
            }
            runtime.record(
                tool_name="inspect_supported_shortcuts",
                request_payload=req,
                response_payload=payload,
                success=True,
            )
            return payload
        except Exception as exc:
            err = handle_bridge_exception(exc)
            runtime.record(
                tool_name="inspect_supported_shortcuts",
                request_payload=req,
                response_payload=err,
                success=False,
            )
            return err

    @mcp.tool()
    async def run_saved_workflow(
        workflow_name: Annotated[str, Field(description="Alphanumeric workflow filename stem (without .json) in ~/.android-mcp/workflows/ or bundled workflows (e.g. 'open_settings_wifi').")],
        variables: Annotated[dict[str, str] | None, Field(description="Optional {key: value} template substitutions for {key} placeholders inside workflow params/conditions.")] = None,
        dry_run: Annotated[bool, Field(description="If True, validate workflow JSON and substitute variables without executing actions on the phone.")] = False,
    ) -> dict[str, Any]:
        """Execute a saved declarative JSON workflow step-by-step using typed actions and pre/postconditions."""
        req = {
            "workflow_name": workflow_name,
            "variables": variables or {},
            "dry_run": dry_run,
        }
        try:
            wf_path, path_err = _resolve_workflow_path(runtime, workflow_name)
            if path_err or wf_path is None:
                code = "invalid_argument" if "Invalid workflow_name" in (path_err or "") else "workflow_not_found"
                err = error_response(path_err or "Workflow not found.", code=code)
                runtime.record(
                    tool_name="run_saved_workflow",
                    request_payload=req,
                    response_payload=err,
                    success=False,
                )
                return err

            try:
                raw_obj = json.loads(wf_path.read_text(encoding="utf-8"))
                workflow = SavedWorkflow.model_validate(raw_obj)
            except (OSError, json.JSONDecodeError, ValidationError) as exc:
                err = error_response(
                    f"Failed to parse workflow '{wf_path.name}': {exc}",
                    code="invalid_workflow",
                )
                runtime.record(
                    tool_name="run_saved_workflow",
                    request_payload=req,
                    response_payload=err,
                    success=False,
                )
                return err

            vars_map = {str(k): str(v) for k, v in (variables or {}).items()}
            step_results: list[dict[str, Any]] = []
            overall_ok = True
            completed_steps = 0

            for idx, step in enumerate(workflow.steps):
                params = _substitute_variables(step.params, vars_map)
                precond = _substitute_variables(step.precondition, vars_map) if step.precondition else None
                postcond = _substitute_variables(step.postcondition, vars_map) if step.postcondition else None

                entry: dict[str, Any] = {
                    "step_index": idx,
                    "action_type": step.action_type,
                    "params": params,
                }

                if dry_run:
                    entry["ok"] = True
                    entry["dry_run"] = True
                    entry["precondition"] = precond
                    entry["postcondition"] = postcond
                    step_results.append(entry)
                    completed_steps += 1
                    continue

                if precond is not None:
                    pre_res = await _eval_condition(runtime, precond)
                    entry["precondition"] = pre_res
                    if not pre_res.get("passed", False):
                        entry["ok"] = False
                        entry["stage"] = "precondition"
                        step_results.append(entry)
                        if step.stop_on_failure:
                            overall_ok = False
                            break
                        continue

                action_res = await _dispatch_typed_action(runtime, step.action_type, params)
                entry["action_result"] = action_res
                action_ok = bool(action_res.get("ok", True))

                if action_ok and postcond is not None:
                    post_res = await _eval_condition(runtime, postcond)
                    entry["postcondition"] = post_res
                    action_ok = bool(post_res.get("passed", False))
                    if not action_ok:
                        entry["stage"] = "postcondition"

                entry["ok"] = action_ok
                step_results.append(entry)
                if action_ok:
                    completed_steps += 1
                elif step.stop_on_failure:
                    overall_ok = False
                    break

            payload = {
                "ok": overall_ok,
                "workflow_name": workflow.name,
                "description": workflow.description,
                "workflow_path": str(wf_path),
                "dry_run": dry_run,
                "completed_steps": completed_steps,
                "total_steps": len(workflow.steps),
                "steps": step_results,
            }
            runtime.record(
                tool_name="run_saved_workflow",
                request_payload=req,
                response_payload=payload,
                success=overall_ok,
            )
            return payload
        except Exception as exc:
            err = handle_bridge_exception(exc)
            runtime.record(
                tool_name="run_saved_workflow",
                request_payload=req,
                response_payload=err,
                success=False,
            )
            return err

    @mcp.tool()
    async def get_device_context() -> dict[str, Any]:
        """Return non-sensitive device display, power, connectivity, and service readiness context."""
        try:
            ctx = await runtime.bridge.get_device_context()
            payload = {"ok": True, **ctx.model_dump()}
            runtime.record(
                tool_name="get_device_context",
                request_payload={},
                response_payload=payload,
                success=True,
            )
            return payload
        except Exception as exc:
            err = handle_bridge_exception(exc)
            runtime.record(
                tool_name="get_device_context",
                request_payload={},
                response_payload=err,
                success=False,
            )
            return err

    @mcp.tool()
    async def request_user_intervention(
        reason: Annotated[str, Field(description="Short reason shown on phone dialog, e.g. '2FA OTP required' or 'Confirm UPI payment'.")],
        instructions: Annotated[str, Field(description="Clear instructions telling the user what to complete on the phone before tapping Done.")],
        timeout_ms: Annotated[int, Field(description="How long to wait for user handoff when wait_for_completion=True (1000..600000 ms).")] = 120000,
        wait_for_completion: Annotated[bool, Field(description="Wait synchronously until user taps Done/Cancel on the phone dialog (True), or return immediately with status='pending_user' (False).")] = True,
        task_id: Annotated[str | None, Field(description="Optional task_id to mark status='waiting_user' while waiting for user input.")] = None,
    ) -> dict[str, Any]:
        """Display an on-device prompt asking the user to complete a protected/manual step (OTP, biometric, CAPTCHA, payment) and hand control back."""
        req = {
            "reason": reason,
            "instructions": instructions,
            "timeout_ms": timeout_ms,
            "wait_for_completion": wait_for_completion,
            "task_id": task_id,
        }
        if not reason.strip() or not instructions.strip():
            err = error_response("Both reason and instructions must be non-empty.", code="invalid_argument")
            runtime.record(
                tool_name="request_user_intervention",
                request_payload=req,
                response_payload=err,
                success=False,
            )
            return err

        clamped_timeout = max(1000, min(int(timeout_ms), 600000))
        tracked_task_id = task_id or (runtime.policy.active_task.task_id if runtime.policy.active_task else None)
        prior_task = runtime.traces.get_task(tracked_task_id) if tracked_task_id else None

        try:
            if prior_task and wait_for_completion:
                runtime.traces.update_task_state(prior_task["task_id"], status="waiting_user")

            res = await runtime.bridge.request_user_intervention(
                reason=reason.strip(),
                instructions=instructions.strip(),
                timeout_ms=clamped_timeout,
                wait_for_completion=wait_for_completion,
            )

            if prior_task and wait_for_completion:
                next_status = prior_task["status"] if res.completed else "paused"
                runtime.traces.update_task_state(prior_task["task_id"], status=next_status)

            payload = res.model_dump()
            runtime.record(
                tool_name="request_user_intervention",
                request_payload=req,
                response_payload=payload,
                success=res.ok,
            )
            return payload
        except Exception as exc:
            if prior_task and wait_for_completion:
                runtime.traces.update_task_state(prior_task["task_id"], status=prior_task["status"])
            err = handle_bridge_exception(exc)
            runtime.record(
                tool_name="request_user_intervention",
                request_payload=req,
                response_payload=err,
                success=False,
            )
            return err
