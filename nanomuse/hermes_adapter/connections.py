"""Bridge for nanoMuse ConnectionsScreen & Vault backed by ``~/.hermes/config.yaml`` and secrets."""

from __future__ import annotations

import re
from pathlib import Path
from typing import Any

from nanomuse.logger import logger

_ENV_KEY_RE = re.compile(r"^([A-Z][A-Z0-9_]{2,})=")


class HermesConnectionsBridge:
    """Reads Hermes model/provider config, MCP server list, and secret key names (never values)."""

    def __init__(self, hermes_home: Path):
        self.hermes_home = hermes_home

    def _load_config_yaml(self) -> dict[str, Any]:
        cfg_file = self.hermes_home / "config.yaml"
        if not cfg_file.is_file():
            return {}
        try:
            import yaml

            data = yaml.safe_load(cfg_file.read_text("utf-8", errors="replace"))
            return data if isinstance(data, dict) else {}
        except Exception as exc:
            logger.debug("Reading ~/.hermes/config.yaml failed: {}", exc)
            return {}

    def secret_names(self) -> list[str]:
        """Return only key names from ``~/.hermes/.env``; values are never read or returned."""
        env_file = self.hermes_home / ".env"
        if not env_file.is_file():
            return []
        names: list[str] = []
        try:
            for line in env_file.read_text("utf-8", errors="replace").splitlines():
                m = _ENV_KEY_RE.match(line.strip())
                if m:
                    names.append(m.group(1))
        except OSError:
            pass
        return sorted(set(names))

    def mcp_servers(self) -> list[dict[str, Any]]:
        cfg = self._load_config_yaml()
        raw = cfg.get("mcp_servers") or cfg.get("mcp") or {}
        out: list[dict[str, Any]] = []
        if isinstance(raw, dict):
            for name, entry in raw.items():
                if not isinstance(entry, dict):
                    continue
                out.append({
                    "name": str(name),
                    "transport": "http" if entry.get("url") else "stdio",
                    "url": str(entry.get("url") or ""),
                    "command": str(entry.get("command") or ""),
                    "enabled": bool(entry.get("enabled", True)),
                    "source": "hermes",
                })
        return out

    def model_summary(self) -> dict[str, Any]:
        cfg = self._load_config_yaml()
        model = cfg.get("model")
        if isinstance(model, dict):
            return {
                "provider": str(model.get("provider") or "hermes"),
                "model": str(model.get("default") or model.get("name") or ""),
                "base_url": str(model.get("base_url") or ""),
                "source": "hermes",
            }
        return {
            "provider": str(cfg.get("provider") or "hermes"),
            "model": str(model or ""),
            "base_url": "",
            "source": "hermes",
        }
