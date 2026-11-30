"""Bridge for nanoMuse ChannelsScreen backed by host ``hermes-gateway.service``."""

from __future__ import annotations

import json
import subprocess
from pathlib import Path
from typing import Any

from nanomuse.logger import logger


class HermesChannelsBridge:
    """Reads Hermes gateway state, channel directory, and pairing records."""

    def __init__(self, hermes_home: Path, hermes_bin: str = "hermes"):
        self.hermes_home = hermes_home
        self.hermes_bin = hermes_bin

    def gateway_running(self) -> bool:
        pid_file = self.hermes_home / "gateway.pid"
        if pid_file.is_file():
            try:
                pid = int(pid_file.read_text("utf-8").strip())
                return Path(f"/proc/{pid}").exists()
            except (ValueError, OSError):
                pass
        try:
            proc = subprocess.run(
                [self.hermes_bin, "gateway", "status"],
                capture_output=True,
                text=True,
                timeout=5.0,
                check=False,
            )
            return proc.returncode == 0 and "active (running)" in (proc.stdout + proc.stderr).lower()
        except Exception as exc:
            logger.debug("hermes gateway status check failed: {}", exc)
            return False

    def channels_view(self) -> dict[str, Any]:
        directory: dict[str, Any] = {}
        dir_file = self.hermes_home / "channel_directory.json"
        if dir_file.is_file():
            try:
                raw = json.loads(dir_file.read_text("utf-8"))
                if isinstance(raw, dict):
                    directory = raw
            except (OSError, json.JSONDecodeError):
                pass

        state: dict[str, Any] = {}
        state_file = self.hermes_home / "gateway_state.json"
        if state_file.is_file():
            try:
                raw = json.loads(state_file.read_text("utf-8"))
                if isinstance(raw, dict):
                    state = raw
            except (OSError, json.JSONDecodeError):
                pass

        channels: list[dict[str, Any]] = []
        platforms = state.get("platforms") or directory.get("platforms") or {}
        if isinstance(platforms, dict):
            for name, info in platforms.items():
                meta = info if isinstance(info, dict) else {}
                channels.append({
                    "id": name,
                    "kind": name,
                    "name": name.capitalize(),
                    "enabled": bool(meta.get("enabled", True)),
                    "connected": bool(meta.get("connected", self.gateway_running())),
                    "source": "hermes-gateway",
                })
        return {
            "running": self.gateway_running(),
            "channels": channels,
            "source": "hermes-gateway",
        }
