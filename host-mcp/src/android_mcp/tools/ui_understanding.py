"""Set 2: UI understanding MCP tools (no screenshots)."""

from __future__ import annotations

import asyncio
import time
from typing import Annotated, Any, Literal
from mcp.server.fastmcp import FastMCP
from pydantic import Field

from android_mcp.tools.common import AppRuntime, error_response, handle_bridge_exception


def register_ui_understanding_tools(mcp: FastMCP, runtime: AppRuntime) -> None:
    """Register Set 2 (UI understanding) tools on the FastMCP server."""

    @mcp.tool()
    async def get_ui_tree(
        raw: Annotated[bool, Field(description="False (default) returns a pruned semantic tree removing decorative layout wrappers; True returns every node.")] = False,
        max_depth: Annotated[int, Field(description="Maximum tree depth to traverse (default 15).")] = 15,
        include_invisible: Annotated[bool, Field(description="Include off-screen/non-visible nodes when True (default False).")] = False,
        window_id: Annotated[int | None, Field(description="Optional window ID from get_window_info().")] = None,
    ) -> dict[str, Any]:
        """Capture the current UI accessibility tree and return snapshot_id plus element_id handles for clicking/typing."""
        req = {
            "raw": raw,
            "max_depth": max_depth,
            "include_invisible": include_invisible,
            "window_id": window_id,
        }
        try:
            snap = await runtime.bridge.get_ui_tree(
                raw=raw,
                max_depth=max_depth,
                include_invisible=include_invisible,
                window_id=window_id,
            )
            if snap.package_name and snap.package_name in runtime.policy.blocked_packages:
                res = error_response(
                    f"Active window package '{snap.package_name}' is protected/blocked by policy.",
                    code="policy_denied",
                    requires_intervention=True,
                    snapshot_id=snap.snapshot_id,
                    package_name=snap.package_name,
                )
                runtime.record(tool_name="get_ui_tree", request_payload=req, response_payload=res, success=False)
                return res

            res = {"ok": True, **snap.model_dump()}
            runtime.record(tool_name="get_ui_tree", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="get_ui_tree", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def find_elements(
        text: Annotated[str | None, Field(description="Substring (or exact match when exact=True) against node text.")] = None,
        content_description: Annotated[str | None, Field(description="Match against accessibility contentDescription.")] = None,
        resource_id: Annotated[str | None, Field(description="Match against Android view resource ID, e.g. 'com.android.settings:id/search_action_bar'.")] = None,
        class_name: Annotated[str | None, Field(description="Filter by Android view class name, e.g. 'android.widget.EditText'.")] = None,
        clickable: Annotated[bool | None, Field(description="Filter to clickable/non-clickable elements.")] = None,
        editable: Annotated[bool | None, Field(description="Filter to editable text fields.")] = None,
        scrollable: Annotated[bool | None, Field(description="Filter to scrollable containers.")] = None,
        enabled: Annotated[bool | None, Field(description="Filter by enabled state.")] = None,
        checked: Annotated[bool | None, Field(description="Filter checkboxes/switches by checked state.")] = None,
        exact: Annotated[bool, Field(description="Require exact string match instead of case-insensitive substring (default False).")] = False,
        snapshot_id: Annotated[str | None, Field(description="Optional existing snapshot_id to query; omit to search a fresh live snapshot.")] = None,
        limit: Annotated[int, Field(description="Maximum matching nodes to return (default 25).")] = 25,
    ) -> dict[str, Any]:
        """Search accessible UI elements by text, content description, resource ID, class, or state; returns snapshot_id and matching element_ids."""
        req = {
            "text": text,
            "content_description": content_description,
            "resource_id": resource_id,
            "class_name": class_name,
            "clickable": clickable,
            "editable": editable,
            "scrollable": scrollable,
            "enabled": enabled,
            "checked": checked,
            "exact": exact,
            "snapshot_id": snapshot_id,
            "limit": limit,
        }
        try:
            resolved_snap_id, elements = await runtime.bridge.find_elements(
                text=text,
                content_description=content_description,
                resource_id=resource_id,
                class_name=class_name,
                clickable=clickable,
                editable=editable,
                scrollable=scrollable,
                enabled=enabled,
                checked=checked,
                exact=exact,
                snapshot_id=snapshot_id,
                limit=limit,
            )
            res = {
                "ok": True,
                "snapshot_id": resolved_snap_id,
                "count": len(elements),
                "elements": [el.model_dump(exclude={"children"}) for el in elements],
            }
            runtime.record(tool_name="find_elements", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="find_elements", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def get_element_details(
        element_id: str,
        snapshot_id: str | None = None,
    ) -> dict[str, Any]:
        """Return actions, bounds, state and parent-child relationships."""
        req = {"element_id": element_id, "snapshot_id": snapshot_id}
        if not element_id.strip():
            res = error_response("element_id must not be empty.", code="invalid_argument")
            runtime.record(tool_name="get_element_details", request_payload=req, response_payload=res, success=False)
            return res
        try:
            details = await runtime.bridge.get_element_details(
                element_id.strip(), snapshot_id=snapshot_id
            )
            res = {"ok": True, **details.model_dump()}
            runtime.record(tool_name="get_element_details", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="get_element_details", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def get_focused_element() -> dict[str, Any]:
        """Identify the currently focused or editable UI element."""
        req: dict[str, Any] = {}
        try:
            focused = await runtime.bridge.get_focused_element()
            res = {"ok": True, **focused.model_dump()}
            runtime.record(tool_name="get_focused_element", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="get_focused_element", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def get_window_info(include_all_windows: bool = False) -> dict[str, Any]:
        """Return active window, package, title and relevant window metadata."""
        req = {"include_all_windows": include_all_windows}
        try:
            info = await runtime.bridge.get_window_info(
                include_all_windows=include_all_windows
            )
            res = {"ok": True, **info.model_dump()}
            runtime.record(tool_name="get_window_info", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="get_window_info", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def get_available_actions(
        element_id: str,
        snapshot_id: str | None = None,
    ) -> dict[str, Any]:
        """List supported actions on an element."""
        req = {"element_id": element_id, "snapshot_id": snapshot_id}
        if not element_id.strip():
            res = error_response("element_id must not be empty.", code="invalid_argument")
            runtime.record(tool_name="get_available_actions", request_payload=req, response_payload=res, success=False)
            return res
        try:
            resolved_snap_id, actions = await runtime.bridge.get_available_actions(
                element_id.strip(), snapshot_id=snapshot_id
            )
            res = {
                "ok": True,
                "snapshot_id": resolved_snap_id,
                "element_id": element_id.strip(),
                "actions": [a.model_dump() for a in actions],
            }
            runtime.record(tool_name="get_available_actions", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="get_available_actions", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def get_ui_diff(
        from_snapshot_id: str | None = None,
        to_snapshot_id: str | None = None,
    ) -> dict[str, Any]:
        """Describe what changed since the previous observation."""
        req = {
            "from_snapshot_id": from_snapshot_id,
            "to_snapshot_id": to_snapshot_id,
        }
        try:
            diff = await runtime.bridge.get_ui_diff(
                from_snapshot_id=from_snapshot_id,
                to_snapshot_id=to_snapshot_id,
            )
            res = {"ok": True, **diff.model_dump()}
            runtime.record(tool_name="get_ui_diff", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="get_ui_diff", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def wait_for_element(
        text: str | None = None,
        content_description: str | None = None,
        resource_id: str | None = None,
        class_name: str | None = None,
        state: Literal["present", "absent", "enabled", "focused", "checked"] = "present",
        timeout_ms: int = 5000,
        poll_interval_ms: int = 250,
        exact: bool = False,
    ) -> dict[str, Any]:
        """Wait for an element or condition with a timeout."""
        req = {
            "text": text,
            "content_description": content_description,
            "resource_id": resource_id,
            "class_name": class_name,
            "state": state,
            "timeout_ms": timeout_ms,
            "poll_interval_ms": poll_interval_ms,
            "exact": exact,
        }
        if not any([text, content_description, resource_id, class_name]):
            res = error_response(
                "Provide at least one selector (text, content_description, resource_id, or class_name).",
                code="invalid_argument",
            )
            runtime.record(tool_name="wait_for_element", request_payload=req, response_payload=res, success=False)
            return res

        deadline = time.monotonic() + max(0, timeout_ms) / 1000.0
        interval_s = max(0.05, poll_interval_ms / 1000.0)
        started = time.monotonic()

        try:
            last_snapshot_id: str | None = None
            while True:
                snap_id, matches = await runtime.bridge.find_elements(
                    text=text,
                    content_description=content_description,
                    resource_id=resource_id,
                    class_name=class_name,
                    exact=exact,
                    limit=10,
                )
                last_snapshot_id = snap_id

                satisfied = False
                matched_node = None
                if state == "absent":
                    satisfied = len(matches) == 0
                elif state == "present" and matches:
                    satisfied = True
                    matched_node = matches[0]
                elif state == "enabled":
                    enabled_hits = [m for m in matches if m.enabled]
                    if enabled_hits:
                        satisfied = True
                        matched_node = enabled_hits[0]
                elif state == "focused":
                    focused_hits = [m for m in matches if m.focused]
                    if focused_hits:
                        satisfied = True
                        matched_node = focused_hits[0]
                elif state == "checked":
                    checked_hits = [m for m in matches if m.checked]
                    if checked_hits:
                        satisfied = True
                        matched_node = checked_hits[0]

                if satisfied:
                    res = {
                        "ok": True,
                        "matched": True,
                        "state": state,
                        "snapshot_id": snap_id,
                        "elapsed_ms": int((time.monotonic() - started) * 1000),
                        "element": matched_node.model_dump(exclude={"children"}) if matched_node else None,
                    }
                    runtime.record(tool_name="wait_for_element", request_payload=req, response_payload=res, success=True)
                    return res

                if time.monotonic() >= deadline:
                    res = error_response(
                        f"Timed out after {timeout_ms}ms waiting for element state '{state}'.",
                        code="timeout",
                        matched=False,
                        state=state,
                        snapshot_id=last_snapshot_id,
                        elapsed_ms=int((time.monotonic() - started) * 1000),
                    )
                    runtime.record(tool_name="wait_for_element", request_payload=req, response_payload=res, success=False)
                    return res

                await asyncio.sleep(min(interval_s, max(0.01, deadline - time.monotonic())))
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="wait_for_element", request_payload=req, response_payload=res, success=False)
            return res
