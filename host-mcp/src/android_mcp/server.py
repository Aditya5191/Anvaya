"""FastMCP entrypoint for the Android MCP host server."""

from __future__ import annotations

import argparse
import os
from mcp.server.fastmcp import FastMCP

from android_mcp.bridge.adb_bridge import AdbCompanionBridge
from android_mcp.bridge.base import DeviceBridge
from android_mcp.bridge.mock_bridge import MockDeviceBridge
from android_mcp.config import Settings, get_settings
from android_mcp.policy.engine import PolicyEngine
from android_mcp.storage.db import TraceStore
from android_mcp.tools.advanced_controls import register_advanced_controls_tools
from android_mcp.tools.app_management import register_app_management_tools
from android_mcp.tools.common import AppRuntime
from android_mcp.tools.events_observation import register_events_observation_tools
from android_mcp.tools.execution_recovery import register_execution_recovery_tools
from android_mcp.tools.native_integrations import register_native_integrations_tools
from android_mcp.tools.touch_navigation import register_touch_navigation_tools
from android_mcp.tools.ui_understanding import register_ui_understanding_tools


def create_server(
    *,
    settings: Settings | None = None,
    bridge: DeviceBridge | None = None,
) -> tuple[FastMCP, AppRuntime]:
    """Construct and wire the FastMCP server and runtime dependencies."""
    cfg = settings or get_settings()
    if bridge is None:
        bridge = MockDeviceBridge() if cfg.mode == "mock" else AdbCompanionBridge(cfg)

    policy = PolicyEngine(
        strict_task_mode=cfg.strict_task_mode,
        allow_silent_mutations=cfg.allow_silent_mutations,
    )
    traces = TraceStore(cfg.db_path)
    runtime = AppRuntime(settings=cfg, bridge=bridge, policy=policy, traces=traces)

    mcp = FastMCP(
        name="android-mcp",
        instructions=(
            "Accessibility-first Android automation MCP server. "
            "Use Set 1 tools to inspect installed apps, resolve aliases, launch apps, "
            "inspect foreground state, open app settings, and launch validated deep links."
        ),
    )

    register_app_management_tools(mcp, runtime)
    register_ui_understanding_tools(mcp, runtime)
    register_touch_navigation_tools(mcp, runtime)
    register_events_observation_tools(mcp, runtime)
    register_native_integrations_tools(mcp, runtime)
    register_execution_recovery_tools(mcp, runtime)
    register_advanced_controls_tools(mcp, runtime)

    @mcp.tool()
    async def get_bridge_health() -> dict[str, object]:
        """Check connection and service readiness of the Android Companion Bridge."""
        try:
            health = await runtime.bridge.health()
            return {"ok": True, "mode": cfg.mode, **health}
        except Exception as exc:
            return {"ok": False, "mode": cfg.mode, "error": str(exc)}

    return mcp, runtime


def main() -> None:
    parser = argparse.ArgumentParser(description="Run Android MCP stdio server")
    parser.add_argument(
        "--mode",
        choices=["adb", "wifi", "mock"],
        default=None,
        help="Override ANDROID_MCP_MODE ('adb', 'wifi', or 'mock')",
    )
    parser.add_argument(
        "--host",
        default=None,
        help="Override ANDROID_MCP_HOST (e.g. phone Wi-Fi IP 192.168.x.x)",
    )
    parser.add_argument(
        "--port",
        type=int,
        default=None,
        help="Override ANDROID_MCP_PORT (default 8765)",
    )
    parser.add_argument(
        "--token",
        default=None,
        help="Override ANDROID_MCP_TOKEN (pairing token shown in Companion App for Wi-Fi mode)",
    )
    args, _ = parser.parse_known_args()
    if args.mode:
        os.environ["ANDROID_MCP_MODE"] = args.mode
    if args.host:
        os.environ["ANDROID_MCP_HOST"] = args.host
    if args.port:
        os.environ["ANDROID_MCP_PORT"] = str(args.port)
    if args.token:
        os.environ["ANDROID_MCP_TOKEN"] = args.token

    mcp, _ = create_server()
    mcp.run(transport="stdio")


if __name__ == "__main__":
    main()
