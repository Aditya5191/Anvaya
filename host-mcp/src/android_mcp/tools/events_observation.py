"""Set 4: Events and observation MCP tools."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Annotated, Any, Literal
from mcp.server.fastmcp import FastMCP
from pydantic import Field

from android_mcp.tools.common import AppRuntime, error_response, handle_bridge_exception


@dataclass
class UiSubscriptionState:
    subscription_id: str
    cursor_seq: int
    event_types: list[str] | None = None
    package_name: str | None = None


class SubscriptionManager:
    """Manages cursor-based UI event subscriptions on the host server."""

    def __init__(self) -> None:
        self._seq = 0
        self._subs: dict[str, UiSubscriptionState] = {}

    def create(
        self,
        *,
        cursor_seq: int,
        event_types: list[str] | None = None,
        package_name: str | None = None,
    ) -> UiSubscriptionState:
        self._seq += 1
        sub_id = f"sub_{self._seq}"
        sub = UiSubscriptionState(
            subscription_id=sub_id,
            cursor_seq=cursor_seq,
            event_types=event_types,
            package_name=package_name,
        )
        self._subs[sub_id] = sub
        return sub

    def get(self, subscription_id: str) -> UiSubscriptionState | None:
        return self._subs.get(subscription_id)


def register_events_observation_tools(mcp: FastMCP, runtime: AppRuntime) -> None:
    """Register Set 4 (Events and observation) tools on the FastMCP server."""
    subs = SubscriptionManager()

    @mcp.tool()
    async def subscribe_ui_events(
        subscription_id: str | None = None,
        event_types: list[str] | None = None,
        package_name: str | None = None,
        since_seq: int | None = None,
        limit: int = 50,
    ) -> dict[str, Any]:
        """Observe window, content, focus and state changes using a cursor-based subscription."""
        req = {
            "subscription_id": subscription_id,
            "event_types": event_types,
            "package_name": package_name,
            "since_seq": since_seq,
            "limit": limit,
        }
        try:
            if subscription_id:
                existing = subs.get(subscription_id)
                if existing is None:
                    res = error_response(
                        f"Unknown subscription_id '{subscription_id}'.",
                        code="not_found",
                    )
                    runtime.record(tool_name="subscribe_ui_events", request_payload=req, response_payload=res, success=False)
                    return res
                eff_types = event_types if event_types is not None else existing.event_types
                eff_pkg = package_name if package_name is not None else existing.package_name
                cursor = since_seq if since_seq is not None else existing.cursor_seq
                batch = await runtime.bridge.get_ui_events(
                    since_seq=cursor,
                    event_types=eff_types,
                    package_name=eff_pkg,
                    limit=limit,
                )
                existing.cursor_seq = batch.latest_seq
                res = {
                    "ok": True,
                    "subscription_id": existing.subscription_id,
                    "cursor_seq": existing.cursor_seq,
                    "latest_seq": batch.latest_seq,
                    "count": len(batch.events),
                    "events": [e.model_dump() for e in batch.events],
                }
                runtime.record(tool_name="subscribe_ui_events", request_payload=req, response_payload=res, success=True)
                return res

            initial_since = 0 if since_seq is None else since_seq
            batch = await runtime.bridge.get_ui_events(
                since_seq=initial_since,
                event_types=event_types,
                package_name=package_name,
                limit=limit,
            )
            created = subs.create(
                cursor_seq=batch.latest_seq,
                event_types=event_types,
                package_name=package_name,
            )
            events_out = [] if since_seq is None else [e.model_dump() for e in batch.events]
            res = {
                "ok": True,
                "subscription_id": created.subscription_id,
                "cursor_seq": created.cursor_seq,
                "latest_seq": batch.latest_seq,
                "count": len(events_out),
                "events": events_out,
            }
            runtime.record(tool_name="subscribe_ui_events", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="subscribe_ui_events", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def wait_for_ui_change(
        since_seq: int | None = None,
        subscription_id: str | None = None,
        event_types: list[str] | None = None,
        package_name: str | None = None,
        timeout_ms: int = 5000,
        settle_ms: int = 200,
    ) -> dict[str, Any]:
        """Wait until the UI changes or a timeout occurs."""
        req = {
            "since_seq": since_seq,
            "subscription_id": subscription_id,
            "event_types": event_types,
            "package_name": package_name,
            "timeout_ms": timeout_ms,
            "settle_ms": settle_ms,
        }
        try:
            eff_since = since_seq
            eff_types = event_types
            eff_pkg = package_name
            sub = subs.get(subscription_id) if subscription_id else None
            if subscription_id and sub is None:
                res = error_response(
                    f"Unknown subscription_id '{subscription_id}'.",
                    code="not_found",
                )
                runtime.record(tool_name="wait_for_ui_change", request_payload=req, response_payload=res, success=False)
                return res
            if sub is not None:
                if eff_since is None:
                    eff_since = sub.cursor_seq
                if eff_types is None:
                    eff_types = sub.event_types
                if eff_pkg is None:
                    eff_pkg = sub.package_name

            batch = await runtime.bridge.wait_for_ui_change(
                since_seq=eff_since,
                event_types=eff_types,
                package_name=eff_pkg,
                timeout_ms=timeout_ms,
                settle_ms=settle_ms,
            )
            if sub is not None:
                sub.cursor_seq = batch.latest_seq
            changed = len(batch.events) > 0
            res = {
                "ok": True,
                "changed": changed,
                "latest_seq": batch.latest_seq,
                "count": len(batch.events),
                "events": [e.model_dump() for e in batch.events],
            }
            runtime.record(tool_name="wait_for_ui_change", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="wait_for_ui_change", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def get_notification_events(
        package_name: str | None = None,
        since_seq: int = 0,
        active_only: bool = True,
        limit: int = 30,
    ) -> dict[str, Any]:
        """Read user-authorized notifications from selected apps."""
        req = {
            "package_name": package_name,
            "since_seq": since_seq,
            "active_only": active_only,
            "limit": limit,
        }
        if package_name and package_name in runtime.policy.blocked_packages:
            res = error_response(
                f"Notifications for '{package_name}' are blocked by policy.",
                code="policy_denied",
                matched_rule="blocked_package",
            )
            runtime.record(tool_name="get_notification_events", request_payload=req, response_payload=res, success=False)
            return res
        try:
            batch = await runtime.bridge.get_notification_events(
                since_seq=since_seq,
                package_name=package_name,
                active_only=active_only,
                limit=limit,
            )
            safe_events = [
                ev.model_dump()
                for ev in batch.events
                if ev.package_name not in runtime.policy.blocked_packages
            ]
            res = {
                "ok": True,
                "latest_seq": batch.latest_seq,
                "listener_enabled": batch.listener_enabled,
                "count": len(safe_events),
                "events": safe_events,
            }
            runtime.record(tool_name="get_notification_events", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="get_notification_events", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def get_action_result(
        action_id: str | None = None,
        wait_settle_ms: int = 250,
    ) -> dict[str, Any]:
        """Return whether an action was dispatched and what was subsequently observed."""
        req = {"action_id": action_id, "wait_settle_ms": wait_settle_ms}
        try:
            obs = await runtime.bridge.get_action_result(
                action_id=action_id, wait_settle_ms=wait_settle_ms
            )
            res = obs.model_dump()
            runtime.record(tool_name="get_action_result", request_payload=req, response_payload=res, success=obs.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="get_action_result", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def verify_ui_condition(
        expected_package: Annotated[str | None, Field(description="Expected foreground package ID, e.g. 'com.android.settings'.")] = None,
        text: Annotated[str | None, Field(description="Expected element text selector.")] = None,
        content_description: Annotated[str | None, Field(description="Expected accessibility contentDescription selector.")] = None,
        resource_id: Annotated[str | None, Field(description="Expected view resource ID selector.")] = None,
        state: Annotated[Literal["present", "absent", "enabled", "focused", "checked"], Field(description="Assertion state against matching element (default 'present').")] = "present",
        exact: Annotated[bool, Field(description="Require exact text/contentDescription match instead of substring.")] = False,
    ) -> dict[str, Any]:
        """Verify live foreground package and/or element state; returns passed=True/False without mutating UI."""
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
                "Provide expected_package and/or an element selector (text, content_description, resource_id).",
                code="invalid_argument",
            )
            runtime.record(tool_name="verify_ui_condition", request_payload=req, response_payload=res, success=False)
            return res
        try:
            verdict = await runtime.bridge.verify_ui_condition(
                expected_package=expected_package,
                text=text,
                content_description=content_description,
                resource_id=resource_id,
                state=state,
                exact=exact,
            )
            res = verdict.model_dump()
            runtime.record(tool_name="verify_ui_condition", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="verify_ui_condition", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def get_execution_trace(
        task_id: str | None = None,
        tool_name: str | None = None,
        limit: int = 50,
    ) -> dict[str, Any]:
        """Return sanitized step-by-step action and observation history."""
        records = runtime.traces.list_traces(
            task_id=task_id, tool_name=tool_name, limit=max(1, min(limit, 500))
        )
        sanitized = [runtime.policy.sanitize_payload(item) for item in records]
        return {
            "ok": True,
            "count": len(sanitized),
            "traces": sanitized,
        }
