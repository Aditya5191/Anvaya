"""Minimal custom Python MCP client example connecting to Android-MCP over stdio."""

from __future__ import annotations

import asyncio
import json
import os
from pathlib import Path
import sys

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


async def main() -> None:
    repo_root = Path(__file__).resolve().parents[1]
    host_dir = repo_root / "host-mcp"
    venv_python = host_dir / ".venv" / "Scripts" / "python.exe"
    python_exec = str(venv_python) if venv_python.is_file() else sys.executable

    mode = os.environ.get("ANDROID_MCP_MODE", "mock")
    env = {
        **os.environ,
        "ANDROID_MCP_MODE": mode,
        "PYTHONPATH": str(host_dir / "src"),
    }

    server = StdioServerParameters(
        command=python_exec,
        args=["-m", "android_mcp.server", "--mode", mode],
        env=env,
    )

    async with stdio_client(server) as (read_stream, write_stream):
        async with ClientSession(read_stream, write_stream) as session:
            await session.initialize()
            tools = await session.list_tools()
            print(f"Connected ({mode} mode). Available tools: {len(tools.tools)}")

            health = await session.call_tool("get_bridge_health", {})
            print("Bridge health:", health.content[0].text)

            ctx = await session.call_tool("get_device_context", {})
            print("Device context:", json.dumps(json.loads(ctx.content[0].text), indent=2))


if __name__ == "__main__":
    asyncio.run(main())
