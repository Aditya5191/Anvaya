"""Set 1: App management MCP tools."""

from __future__ import annotations

from typing import Annotated, Any
from mcp.server.fastmcp import FastMCP
from pydantic import Field

from android_mcp.tools.common import AppRuntime, error_response, handle_bridge_exception


def register_app_management_tools(mcp: FastMCP, runtime: AppRuntime) -> None:
    """Register Set 1 (App management) tools on the FastMCP server."""

    @mcp.tool()
    async def list_installed_apps(
        include_system: bool = False,
        launchable_only: bool = True,
        query: str | None = None,
    ) -> dict[str, Any]:
        """Return launchable apps, names, package IDs and availability."""
        req = {
            "include_system": include_system,
            "launchable_only": launchable_only,
            "query": query,
        }
        try:
            apps = await runtime.bridge.list_installed_apps(
                include_system=include_system,
                launchable_only=launchable_only,
                query=query,
            )
            visible_apps = [
                {
                    **app.model_dump(),
                    "blocked_by_policy": app.package_name in runtime.policy.blocked_packages,
                }
                for app in apps
            ]
            res = {"ok": True, "count": len(visible_apps), "apps": visible_apps}
            runtime.record(tool_name="list_installed_apps", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="list_installed_apps", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def resolve_app(
        alias_or_name: Annotated[str, Field(description="Spoken alias or partial app name, e.g. 'messages', 'calendar', 'camera', 'whatsapp'.")],
        limit: Annotated[int, Field(description="Maximum candidate matches to return.")] = 5,
    ) -> dict[str, Any]:
        """Resolve a spoken alias or partial app name to installed Android package IDs ranked by confidence."""
        req = {"alias_or_name": alias_or_name, "limit": limit}
        if not alias_or_name.strip():
            res = error_response("alias_or_name must not be empty.", code="invalid_argument")
            runtime.record(tool_name="resolve_app", request_payload=req, response_payload=res, success=False)
            return res
        try:
            matches = await runtime.bridge.resolve_app(alias_or_name, limit=limit)
            payload_matches = [
                {
                    "package_name": m.app.package_name,
                    "app_name": m.app.app_name,
                    "launchable": m.app.launchable,
                    "enabled": m.app.enabled,
                    "score": m.score,
                    "matched_by": m.matched_by,
                    "blocked_by_policy": m.app.package_name in runtime.policy.blocked_packages,
                }
                for m in matches
            ]
            res = {
                "ok": True,
                "query": alias_or_name,
                "best_match": payload_matches[0] if payload_matches else None,
                "matches": payload_matches,
            }
            runtime.record(tool_name="resolve_app", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="resolve_app", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def launch_app(
        package_name: str | None = None,
        alias_or_name: str | None = None,
        activity_name: str | None = None,
    ) -> dict[str, Any]:
        """Open an app using its verified package or launch intent."""
        req = {
            "package_name": package_name,
            "alias_or_name": alias_or_name,
            "activity_name": activity_name,
        }
        target_pkg = package_name
        try:
            if not target_pkg:
                if not alias_or_name or not alias_or_name.strip():
                    res = error_response(
                        "Provide either package_name or alias_or_name.", code="invalid_argument"
                    )
                    runtime.record(tool_name="launch_app", request_payload=req, response_payload=res, success=False)
                    return res
                matches = await runtime.bridge.resolve_app(alias_or_name, limit=1)
                if not matches:
                    res = error_response(
                        f"No installed launchable app matched '{alias_or_name}'.",
                        code="app_not_found",
                    )
                    runtime.record(tool_name="launch_app", request_payload=req, response_payload=res, success=False)
                    return res
                target_pkg = matches[0].app.package_name

            decision = runtime.policy.check_package(target_pkg, capability="app_launch")
            if not decision.allowed:
                res = error_response(
                    decision.reason,
                    code="policy_denied",
                    requires_intervention=decision.requires_intervention,
                    matched_rule=decision.matched_rule,
                )
                runtime.record(tool_name="launch_app", request_payload=req, response_payload=res, success=False)
                return res

            result = await runtime.bridge.launch_app(
                package_name=target_pkg,
                activity_name=activity_name,
            )
            res = result.model_dump()
            runtime.record(tool_name="launch_app", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="launch_app", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def get_foreground_app() -> dict[str, Any]:
        """Identify the current foreground package and activity where available."""
        req: dict[str, Any] = {}
        try:
            fg = await runtime.bridge.get_foreground_app()
            res = {"ok": True, **fg.model_dump()}
            runtime.record(tool_name="get_foreground_app", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="get_foreground_app", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def open_app_settings(package_name: str) -> dict[str, Any]:
        """Open Android settings for a particular app."""
        req = {"package_name": package_name}
        decision = runtime.policy.check_capability("app_settings", mutating=True)
        if not decision.allowed:
            res = error_response(decision.reason, code="policy_denied", matched_rule=decision.matched_rule)
            runtime.record(tool_name="open_app_settings", request_payload=req, response_payload=res, success=False)
            return res
        if not package_name.strip() or "." not in package_name:
            res = error_response(
                f"Invalid package_name '{package_name}'.", code="invalid_argument"
            )
            runtime.record(tool_name="open_app_settings", request_payload=req, response_payload=res, success=False)
            return res
        try:
            result = await runtime.bridge.open_app_settings(package_name.strip())
            res = result.model_dump()
            runtime.record(tool_name="open_app_settings", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="open_app_settings", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def launch_deep_link(
        uri: str,
        package_name: str | None = None,
        action: str | None = None,
    ) -> dict[str, Any]:
        """Open a validated supported deep link or intent."""
        req = {"uri": uri, "package_name": package_name, "action": action}
        decision = runtime.policy.check_deep_link(uri, package_name=package_name)
        if not decision.allowed:
            res = error_response(
                decision.reason,
                code="policy_denied",
                requires_intervention=decision.requires_intervention,
                matched_rule=decision.matched_rule,
            )
            runtime.record(tool_name="launch_deep_link", request_payload=req, response_payload=res, success=False)
            return res
        try:
            result = await runtime.bridge.launch_deep_link(
                uri=uri.strip(),
                package_name=package_name,
                action=action,
            )
            res = result.model_dump()
            runtime.record(tool_name="launch_deep_link", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="launch_deep_link", request_payload=req, response_payload=res, success=False)
            return res
