"""Tests for Wi-Fi transport mode and Bearer token authentication."""

from __future__ import annotations

from pathlib import Path
import httpx
import pytest

from android_mcp.bridge.adb_bridge import AdbCompanionBridge
from android_mcp.config import Settings


@pytest.mark.anyio
async def test_wifi_mode_skips_adb_and_sends_bearer_token(tmp_path: Path):
    captured: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        captured.append(request)
        if request.headers.get("Authorization") != "Bearer test-secret-token":
            return httpx.Response(401, json={"error": "Unauthorized"})
        return httpx.Response(
            200,
            json={
                "status": "ok",
                "mode": "wifi",
                "accessibility_enabled": True,
                "notification_listener_enabled": True,
                "sdk_int": 35,
            },
        )

    settings = Settings(
        mode="wifi",
        companion_host="192.168.1.50",
        companion_port=8765,
        companion_token="test-secret-token",
        auto_adb_forward=True,
        data_dir=tmp_path / "wifi_data",
    )
    bridge = AdbCompanionBridge(settings, transport=httpx.MockTransport(handler))
    try:
        health = await bridge.health()
        assert health["status"] == "ok"
        assert health["mode"] == "wifi"
        assert len(captured) == 1
        assert str(captured[0].url) == "http://192.168.1.50:8765/health"
        assert captured[0].headers["Authorization"] == "Bearer test-secret-token"
    finally:
        await bridge.close()
