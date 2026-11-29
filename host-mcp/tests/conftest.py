"""Pytest fixtures for Android MCP tests."""

from __future__ import annotations

from pathlib import Path
import pytest

from android_mcp.bridge.mock_bridge import MockDeviceBridge
from android_mcp.config import Settings
from android_mcp.server import create_server


@pytest.fixture
def anyio_backend():
    return "asyncio"


@pytest.fixture
def mock_runtime(tmp_path: Path):
    settings = Settings(
        mode="mock",
        data_dir=tmp_path / "data",
        strict_task_mode=False,
    )
    bridge = MockDeviceBridge()
    mcp, runtime = create_server(settings=settings, bridge=bridge)
    return mcp, runtime


@pytest.fixture
def strict_runtime(tmp_path: Path):
    settings = Settings(
        mode="mock",
        data_dir=tmp_path / "strict_data",
        strict_task_mode=True,
    )
    bridge = MockDeviceBridge()
    mcp, runtime = create_server(settings=settings, bridge=bridge)
    return mcp, runtime
