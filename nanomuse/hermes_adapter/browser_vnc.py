"""Live VNC browser sidebar coordinator for Hermes browser tools.

Preserves the ``my-fork`` LiveVnc sidebar experience:
- ``LiveVnc.tsx`` renders ``/vnc/vnc.html`` proxied by ``nanomuse/server/api.py``.
- Whenever Hermes invokes a browser tool (``browser_*``, ``navigate``,
  ``computer_use``, ``playwright``, or emits ``browser.progress``), we emit a
  nanoMuse ``browser`` event on the thread timeline and EventBus so
  ``MuseSheet.tsx`` docks open automatically on the right sidebar.
"""

from __future__ import annotations

import os
from dataclasses import dataclass
from typing import Any

BROWSER_TOOL_PREFIXES = (
    "browser_",
    "browser.",
    "web_browser",
    "playwright",
    "computer_use",
)
BROWSER_TOOL_NAMES = frozenset({
    "browser",
    "navigate",
    "open_url",
    "click",
    "type_text",
    "scroll",
    "screenshot",
    "browser_navigate",
    "browser_click",
    "browser_type",
    "browser_snapshot",
    "browser_vision",
    "browser_back",
    "browser_press",
    "browser_scroll",
    "browser_console",
    "browser_get_images",
})


def is_browser_tool(tool_name: str) -> bool:
    name = (tool_name or "").strip().lower()
    if not name:
        return False
    if name in BROWSER_TOOL_NAMES:
        return True
    return any(name.startswith(p) for p in BROWSER_TOOL_PREFIXES)


@dataclass
class BrowserSessionState:
    active: bool = False
    url: str = ""
    title: str = ""
    thread_id: str = "main"
    vnc_display: str = ":1"

    def to_dict(self) -> dict[str, Any]:
        return {
            "active": self.active,
            "url": self.url,
            "title": self.title,
            "thread": self.thread_id,
            "backend": "vnc",
            "display": self.vnc_display,
            "vnc_url": "/vnc/vnc.html",
        }


class HermesBrowserVnc:
    """Tracks Hermes browser activity and bridges it to nanoMuse's LiveVnc sidebar."""

    def __init__(self, display: str | None = None):
        self.display = display or os.environ.get("HERMES_VNC_DISPLAY", ":1")
        self.state = BrowserSessionState(vnc_display=self.display)

    def on_tool_event(
        self,
        thread_id: str,
        tool_name: str,
        args: dict[str, Any] | None = None,
        *,
        url: str = "",
        title: str = "",
    ) -> dict[str, Any] | None:
        if not is_browser_tool(tool_name):
            return None
        args = args or {}
        extracted_url = (
            url
            or str(args.get("url") or args.get("href") or args.get("target_url") or "").strip()
        )
        self.state.active = True
        self.state.thread_id = thread_id
        if extracted_url:
            self.state.url = extracted_url
        if title:
            self.state.title = title
        return {
            "kind": "browser",
            "thread": thread_id,
            "open": True,
            "url": self.state.url,
            "title": self.state.title or tool_name,
            "backend": "vnc",
        }

    def on_browser_progress(self, thread_id: str, payload: dict[str, Any]) -> dict[str, Any]:
        self.state.active = True
        self.state.thread_id = thread_id
        url = str(payload.get("url") or "").strip()
        msg = str(payload.get("message") or "").strip()
        if url:
            self.state.url = url
        if msg:
            self.state.title = msg
        return {
            "kind": "browser",
            "thread": thread_id,
            "open": True,
            "url": self.state.url,
            "title": self.state.title or "Live browser",
            "backend": "vnc",
        }
