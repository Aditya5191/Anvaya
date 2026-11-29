"""Set 3: Touch and navigation MCP tools."""

from __future__ import annotations

from typing import Annotated, Any, Literal
from mcp.server.fastmcp import FastMCP
from pydantic import Field

from android_mcp.tools.common import AppRuntime, error_response, handle_bridge_exception


async def _check_foreground_and_capability(
    runtime: AppRuntime, capability: str
) -> dict[str, Any] | None:
    """Enforce task capability and foreground package policy before mutating UI."""
    cap = runtime.policy.check_capability(capability, mutating=True)
    if not cap.allowed:
        return error_response(cap.reason, code="policy_denied", matched_rule=cap.matched_rule)

    fg = await runtime.bridge.get_foreground_app()
    if fg.package_name:
        if fg.package_name in runtime.policy.blocked_packages:
            return error_response(
                f"Active foreground app '{fg.package_name}' is protected/blocked by policy.",
                code="policy_denied",
                requires_intervention=True,
                matched_rule="blocked_package",
                package_name=fg.package_name,
            )
        task = runtime.policy.active_task
        if (
            task is not None
            and not task.is_default_session
            and task.allowed_packages
            and fg.package_name not in task.allowed_packages
            and "*" not in task.allowed_packages
        ):
            return error_response(
                f"Active app '{fg.package_name}' is outside active task allowed_packages scope.",
                code="policy_denied",
                matched_rule="task_package_scope",
                package_name=fg.package_name,
            )
    return None


async def _run_global_nav(
    runtime: AppRuntime, tool_name: str, action: str
) -> dict[str, Any]:
    req: dict[str, Any] = {}
    cap = runtime.policy.check_capability("navigation", mutating=True)
    if not cap.allowed:
        res = error_response(cap.reason, code="policy_denied", matched_rule=cap.matched_rule)
        runtime.record(tool_name=tool_name, request_payload=req, response_payload=res, success=False)
        return res
    try:
        result = await runtime.bridge.global_action(action)
        res = result.model_dump()
        runtime.record(tool_name=tool_name, request_payload=req, response_payload=res, success=result.ok)
        return res
    except Exception as exc:
        res = handle_bridge_exception(exc)
        runtime.record(tool_name=tool_name, request_payload=req, response_payload=res, success=False)
        return res


def register_touch_navigation_tools(mcp: FastMCP, runtime: AppRuntime) -> None:
    """Register Set 3 (Touch and navigation) tools on the FastMCP server."""

    @mcp.tool()
    async def click_element(
        element_id: Annotated[str, Field(description="Element ID from get_ui_tree() or find_elements().")],
        snapshot_id: Annotated[str | None, Field(description="Snapshot ID returned alongside element_id so stale screens are detected cleanly.")] = None,
        fallback_to_ancestor: Annotated[bool, Field(description="If node isn't directly clickable, walk up to nearest clickable ancestor (default True).")] = True,
    ) -> dict[str, Any]:
        """Click an element visibly via Android AccessibilityService (re-fetch snapshot_id after UI transitions)."""
        req = {
            "element_id": element_id,
            "snapshot_id": snapshot_id,
            "fallback_to_ancestor": fallback_to_ancestor,
        }
        if not element_id.strip():
            res = error_response("element_id must not be empty.", code="invalid_argument")
            runtime.record(tool_name="click_element", request_payload=req, response_payload=res, success=False)
            return res
        try:
            denied = await _check_foreground_and_capability(runtime, "ui_interact")
            if denied:
                runtime.record(tool_name="click_element", request_payload=req, response_payload=denied, success=False)
                return denied
            result = await runtime.bridge.click_element(
                element_id.strip(),
                snapshot_id=snapshot_id,
                fallback_to_ancestor=fallback_to_ancestor,
            )
            res = result.model_dump()
            runtime.record(tool_name="click_element", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="click_element", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def long_click_element(
        element_id: str,
        snapshot_id: str | None = None,
        fallback_to_ancestor: bool = True,
    ) -> dict[str, Any]:
        """Long-press an accessible node."""
        req = {
            "element_id": element_id,
            "snapshot_id": snapshot_id,
            "fallback_to_ancestor": fallback_to_ancestor,
        }
        if not element_id.strip():
            res = error_response("element_id must not be empty.", code="invalid_argument")
            runtime.record(tool_name="long_click_element", request_payload=req, response_payload=res, success=False)
            return res
        try:
            denied = await _check_foreground_and_capability(runtime, "ui_interact")
            if denied:
                runtime.record(tool_name="long_click_element", request_payload=req, response_payload=denied, success=False)
                return denied
            result = await runtime.bridge.long_click_element(
                element_id.strip(),
                snapshot_id=snapshot_id,
                fallback_to_ancestor=fallback_to_ancestor,
            )
            res = result.model_dump()
            runtime.record(tool_name="long_click_element", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="long_click_element", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def set_text(
        element_id: Annotated[str, Field(description="Editable element ID from find_elements(editable=True) or get_ui_tree().")],
        text: Annotated[str, Field(description="Text to enter (automatically redacted in trace logs if target is a password field).")],
        snapshot_id: Annotated[str | None, Field(description="Snapshot ID containing element_id.")] = None,
        clear_first: Annotated[bool, Field(description="Clear existing field text before setting (default True).")] = True,
        submit: Annotated[bool, Field(description="Trigger IME submit/Enter action after setting text (default False).")] = False,
    ) -> dict[str, Any]:
        """Set text into an editable UI field (and optionally submit IME search/send)."""
        req = {
            "element_id": element_id,
            "text": text,
            "snapshot_id": snapshot_id,
            "clear_first": clear_first,
            "submit": submit,
        }
        if not element_id.strip():
            res = error_response("element_id must not be empty.", code="invalid_argument")
            runtime.record(tool_name="set_text", request_payload=req, response_payload=res, success=False)
            return res
        try:
            denied = await _check_foreground_and_capability(runtime, "text_input")
            if denied:
                runtime.record(tool_name="set_text", request_payload=req, response_payload=denied, success=False)
                return denied
            result = await runtime.bridge.set_text(
                element_id.strip(),
                text,
                snapshot_id=snapshot_id,
                clear_first=clear_first,
                submit=submit,
            )
            res = result.model_dump()
            trace_req = (
                {**req, "text": "[REDACTED_PASSWORD]"}
                if result.details.get("is_password")
                else req
            )
            runtime.record(tool_name="set_text", request_payload=trace_req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="set_text", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def scroll_element(
        element_id: str | None = None,
        direction: Literal["down", "up", "left", "right", "forward", "backward"] = "down",
        snapshot_id: str | None = None,
    ) -> dict[str, Any]:
        """Scroll an identified container in a specified direction."""
        req = {
            "element_id": element_id,
            "direction": direction,
            "snapshot_id": snapshot_id,
        }
        try:
            denied = await _check_foreground_and_capability(runtime, "ui_interact")
            if denied:
                runtime.record(tool_name="scroll_element", request_payload=req, response_payload=denied, success=False)
                return denied
            result = await runtime.bridge.scroll_element(
                element_id=element_id.strip() if element_id else None,
                direction=direction,
                snapshot_id=snapshot_id,
            )
            res = result.model_dump()
            runtime.record(tool_name="scroll_element", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="scroll_element", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def tap_coordinates(x: int, y: int) -> dict[str, Any]:
        """Tap within validated bounds when semantic actions fail."""
        req = {"x": x, "y": y}
        if x < 0 or y < 0:
            res = error_response("Coordinates x and y must be non-negative.", code="invalid_argument")
            runtime.record(tool_name="tap_coordinates", request_payload=req, response_payload=res, success=False)
            return res
        try:
            denied = await _check_foreground_and_capability(runtime, "ui_interact")
            if denied:
                runtime.record(tool_name="tap_coordinates", request_payload=req, response_payload=denied, success=False)
                return denied
            result = await runtime.bridge.tap_coordinates(x, y)
            res = result.model_dump()
            runtime.record(tool_name="tap_coordinates", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="tap_coordinates", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def swipe(
        start_x: int,
        start_y: int,
        end_x: int,
        end_y: int,
        duration_ms: int = 300,
    ) -> dict[str, Any]:
        """Perform a bounded swipe gesture."""
        req = {
            "start_x": start_x,
            "start_y": start_y,
            "end_x": end_x,
            "end_y": end_y,
            "duration_ms": duration_ms,
        }
        if min(start_x, start_y, end_x, end_y) < 0:
            res = error_response("Swipe coordinates must be non-negative.", code="invalid_argument")
            runtime.record(tool_name="swipe", request_payload=req, response_payload=res, success=False)
            return res
        if not (50 <= duration_ms <= 5000):
            res = error_response("duration_ms must be between 50 and 5000.", code="invalid_argument")
            runtime.record(tool_name="swipe", request_payload=req, response_payload=res, success=False)
            return res
        try:
            denied = await _check_foreground_and_capability(runtime, "ui_interact")
            if denied:
                runtime.record(tool_name="swipe", request_payload=req, response_payload=denied, success=False)
                return denied
            result = await runtime.bridge.swipe(
                start_x, start_y, end_x, end_y, duration_ms=duration_ms
            )
            res = result.model_dump()
            runtime.record(tool_name="swipe", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="swipe", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def press_back() -> dict[str, Any]:
        """Navigate back."""
        return await _run_global_nav(runtime, "press_back", "back")

    @mcp.tool()
    async def press_home() -> dict[str, Any]:
        """Navigate to the home screen."""
        return await _run_global_nav(runtime, "press_home", "home")

    @mcp.tool()
    async def open_recents() -> dict[str, Any]:
        """Open recent apps."""
        return await _run_global_nav(runtime, "open_recents", "recents")

    @mcp.tool()
    async def open_notifications() -> dict[str, Any]:
        """Expand notifications where supported."""
        return await _run_global_nav(runtime, "open_notifications", "notifications")

    @mcp.tool()
    async def open_quick_settings() -> dict[str, Any]:
        """Open quick settings where supported."""
        return await _run_global_nav(runtime, "open_quick_settings", "quick_settings")
