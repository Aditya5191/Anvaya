"""Runtime configuration for Android MCP host server."""

from __future__ import annotations

import os
from pathlib import Path
from pydantic import BaseModel, Field


def _default_data_dir() -> Path:
    custom = os.environ.get("ANDROID_MCP_DATA_DIR")
    if custom:
        return Path(custom).expanduser()
    return Path.home() / ".android-mcp"


class Settings(BaseModel):
    """Host MCP configuration loaded from environment variables."""

    mode: str = Field(
        default_factory=lambda: os.environ.get("ANDROID_MCP_MODE", "adb").lower(),
        description="'adb' (USB tunnel), 'wifi' (direct LAN), or 'mock' (local simulator).",
    )
    companion_host: str = Field(
        default_factory=lambda: os.environ.get("ANDROID_MCP_HOST", "127.0.0.1")
    )
    companion_port: int = Field(
        default_factory=lambda: int(os.environ.get("ANDROID_MCP_PORT", "8765"))
    )
    companion_token: str | None = Field(
        default_factory=lambda: os.environ.get("ANDROID_MCP_TOKEN") or None
    )
    auto_adb_forward: bool = Field(
        default_factory=lambda: os.environ.get("ANDROID_MCP_AUTO_FORWARD", "true").lower()
        in {"1", "true", "yes"}
    )
    strict_task_mode: bool = Field(
        default_factory=lambda: os.environ.get("ANDROID_MCP_STRICT_TASKS", "false").lower()
        in {"1", "true", "yes"}
    )
    allow_silent_mutations: bool = Field(
        default_factory=lambda: os.environ.get("ANDROID_MCP_ALLOW_SILENT_MUTATIONS", "false").lower()
        in {"1", "true", "yes"}
    )
    data_dir: Path = Field(default_factory=_default_data_dir)
    request_timeout_s: float = 15.0

    @property
    def base_url(self) -> str:
        return f"http://{self.companion_host}:{self.companion_port}"

    @property
    def ws_url(self) -> str:
        return f"ws://{self.companion_host}:{self.companion_port}/ws/events"

    @property
    def db_path(self) -> Path:
        return self.data_dir / "traces.db"

    @property
    def workflows_dir(self) -> Path:
        return self.data_dir / "workflows"


def get_settings() -> Settings:
    settings = Settings()
    settings.data_dir.mkdir(parents=True, exist_ok=True)
    settings.workflows_dir.mkdir(parents=True, exist_ok=True)
    return settings
