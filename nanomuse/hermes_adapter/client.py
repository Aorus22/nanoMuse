"""Async JSON-RPC 2.0 client for Hermes Agent ``tui_gateway``.

Supports two transports that speak the exact same newline-delimited JSON-RPC
wire protocol:

1. ``ws`` — connects to a running ``hermes dashboard`` / ``hermes serve``
   WebSocket endpoint (default ``ws://127.0.0.1:9119/api/ws``).
2. ``stdio`` — spawns ``python -u -m tui_gateway.entry`` against the host's
   ``~/.hermes`` directory directly (zero auth friction, shares the same
   ``state.db``, ``kanban.db``, ``memories/``, ``skills/``, and ``cron/``).
3. ``auto`` (default) — tries ``ws`` when ``ws_url`` and ``auth_token`` are
   available (or ``ws`` accepts without a token), and falls back to ``stdio``.
"""

from __future__ import annotations

import asyncio
import contextlib
import json
import os
import shutil
import sys
import uuid
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from nanomuse.logger import logger

EventCallback = Callable[[str, str, dict[str, Any]], Awaitable[None] | None]


class HermesRPCError(RuntimeError):
    """Error returned by the Hermes ``tui_gateway`` JSON-RPC server."""

    def __init__(self, code: int, message: str):
        super().__init__(f"Hermes RPC error {code}: {message}")
        self.code = code
        self.message = message


def _default_hermes_home() -> Path:
    raw = os.environ.get("HERMES_HOME", "").strip()
    return Path(raw).expanduser() if raw else Path.home() / ".hermes"


def _default_hermes_python() -> str:
    env_py = os.environ.get("HERMES_PYTHON", "").strip()
    if env_py:
        return env_py
    for candidate in (
        "/usr/local/lib/hermes-agent/venv/bin/python",
        "/opt/hermes-agent/venv/bin/python",
    ):
        if Path(candidate).is_file():
            return candidate
    return sys.executable


def _default_hermes_bin() -> str:
    env_bin = os.environ.get("HERMES_BIN", "").strip()
    if env_bin:
        return env_bin
    found = shutil.which("hermes")
    if found:
        return found
    for candidate in ("/usr/local/bin/hermes", "/usr/bin/hermes"):
        if Path(candidate).is_file():
            return candidate
    return "hermes"


@dataclass
class HermesClientConfig:
    transport: str = field(
        default_factory=lambda: os.environ.get("HERMES_TRANSPORT", "auto").strip().lower() or "auto"
    )
    ws_url: str = field(
        default_factory=lambda: os.environ.get("HERMES_WS_URL", "ws://127.0.0.1:9119/api/ws").strip()
    )
    auth_token: str = field(
        default_factory=lambda: (
            os.environ.get("HERMES_AUTH_TOKEN")
            or os.environ.get("HERMES_DASHBOARD_SESSION_TOKEN")
            or ""
        ).strip()
    )
    hermes_home: Path = field(default_factory=_default_hermes_home)
    hermes_python: str = field(default_factory=_default_hermes_python)
    hermes_bin: str = field(default_factory=_default_hermes_bin)
    hermes_repo: Path = field(
        default_factory=lambda: Path(
            os.environ.get("HERMES_AGENT_DIR", "/usr/local/lib/hermes-agent")
        )
    )
    profile: str = field(default_factory=lambda: os.environ.get("HERMES_PROFILE", "").strip())
    vnc_display: str = field(default_factory=lambda: os.environ.get("HERMES_VNC_DISPLAY", ":1").strip())
    connect_timeout: float = 10.0
    rpc_timeout: float = 60.0


class HermesClient:
    """Persistent async JSON-RPC 2.0 client for Hermes ``tui_gateway``."""

    def __init__(self, config: HermesClientConfig | None = None):
        self.config = config or HermesClientConfig()
        self._listeners: list[EventCallback] = []
        self._pending: dict[str, asyncio.Future[dict[str, Any]]] = {}
        self._ws: Any = None
        self._proc: asyncio.subprocess.Process | None = None
        self._reader_task: asyncio.Task[None] | None = None
        self._write_lock = asyncio.Lock()
        self._ready = asyncio.Event()
        self._closed = False
        self._active_transport: str = ""
        self._gateway_info: dict[str, Any] = {}

    @property
    def connected(self) -> bool:
        return self._ready.is_set() and not self._closed

    @property
    def active_transport(self) -> str:
        return self._active_transport

    @property
    def gateway_info(self) -> dict[str, Any]:
        return dict(self._gateway_info)

    def on_event(self, callback: EventCallback) -> Callable[[], None]:
        self._listeners.append(callback)

        def _unsub() -> None:
            with contextlib.suppress(ValueError):
                self._listeners.remove(callback)

        return _unsub

    async def start(self) -> None:
        """Connect to Hermes via WS or stdio and wait briefly for ``gateway.ready``."""
        self._closed = False
        self._ready.clear()
        mode = self.config.transport
        if mode == "ws":
            await self._connect_ws()
        elif mode == "stdio":
            await self._connect_stdio()
        else:
            try:
                await self._connect_ws()
            except Exception as exc:
                logger.info("Hermes WS connect unavailable ({}); falling back to stdio", exc)
                await self._connect_stdio()

    async def stop(self) -> None:
        self._closed = True
        self._ready.clear()
        if self._reader_task is not None:
            self._reader_task.cancel()
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await self._reader_task
            self._reader_task = None
        if self._ws is not None:
            with contextlib.suppress(Exception):
                await self._ws.close()
            self._ws = None
        if self._proc is not None:
            with contextlib.suppress(Exception):
                self._proc.terminate()
            with contextlib.suppress(Exception):
                await asyncio.wait_for(self._proc.wait(), timeout=3.0)
            if self._proc.returncode is None:
                with contextlib.suppress(Exception):
                    self._proc.kill()
            self._proc = None
        for fut in list(self._pending.values()):
            if not fut.done():
                fut.set_exception(ConnectionError("Hermes client stopped"))
        self._pending.clear()
        self._active_transport = ""

    async def _connect_ws(self) -> None:
        import websockets

        headers: dict[str, str] = {}
        url = self.config.ws_url
        if self.config.auth_token:
            headers["X-Hermes-Session-Token"] = self.config.auth_token
            headers["Authorization"] = f"Bearer {self.config.auth_token}"
        ws = await asyncio.wait_for(
            websockets.connect(
                url,
                additional_headers=headers or None,
                max_size=None,
                open_timeout=self.config.connect_timeout,
            ),
            timeout=self.config.connect_timeout + 1.0,
        )
        self._ws = ws
        self._active_transport = "ws"
        self._reader_task = asyncio.create_task(self._read_ws_loop(), name="hermes-ws-reader")
        try:
            await asyncio.wait_for(self._ready.wait(), timeout=self.config.connect_timeout)
        except asyncio.TimeoutError:
            # Server may already be ready without emitting a fresh frame; keep going if open.
            self._ready.set()

    async def _connect_stdio(self) -> None:
        env = os.environ.copy()
        env["PYTHONUNBUFFERED"] = "1"
        env["HERMES_HOME"] = str(self.config.hermes_home)
        if self.config.vnc_display:
            env.setdefault("DISPLAY", self.config.vnc_display)
        if self.config.hermes_repo.is_dir():
            existing_pp = env.get("PYTHONPATH", "")
            env["PYTHONPATH"] = (
                f"{self.config.hermes_repo}:{existing_pp}"
                if existing_pp
                else str(self.config.hermes_repo)
            )
        proc = await asyncio.create_subprocess_exec(
            self.config.hermes_python,
            "-u",
            "-m",
            "tui_gateway.entry",
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            env=env,
        )
        self._proc = proc
        self._active_transport = "stdio"
        self._reader_task = asyncio.create_task(self._read_stdio_loop(), name="hermes-stdio-reader")
        await asyncio.wait_for(self._ready.wait(), timeout=self.config.connect_timeout)

    async def _read_ws_loop(self) -> None:
        try:
            async for raw in self._ws:
                if isinstance(raw, bytes):
                    raw = raw.decode("utf-8", errors="replace")
                for line in raw.splitlines():
                    line = line.strip()
                    if line:
                        await self._handle_line(line)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            logger.warning("Hermes WS reader ended: {}", exc)
        finally:
            self._ready.clear()
            self._fail_pending("Hermes WS connection closed")

    async def _read_stdio_loop(self) -> None:
        assert self._proc is not None and self._proc.stdout is not None
        try:
            while True:
                raw = await self._proc.stdout.readline()
                if not raw:
                    break
                line = raw.decode("utf-8", errors="replace").strip()
                if line:
                    await self._handle_line(line)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            logger.warning("Hermes stdio reader ended: {}", exc)
        finally:
            self._ready.clear()
            self._fail_pending("Hermes stdio gateway exited")

    def _fail_pending(self, reason: str) -> None:
        for fut in list(self._pending.values()):
            if not fut.done():
                fut.set_exception(ConnectionError(reason))
        self._pending.clear()

    async def _handle_line(self, line: str) -> None:
        try:
            frame = json.loads(line)
        except json.JSONDecodeError:
            logger.debug("Ignoring non-JSON line from Hermes gateway: {}", line[:120])
            return
        if not isinstance(frame, dict):
            return

        # Response to an RPC request
        if "id" in frame and ("result" in frame or "error" in frame):
            rid = str(frame["id"])
            fut = self._pending.pop(rid, None)
            if fut is not None and not fut.done():
                if "error" in frame and frame["error"] is not None:
                    err = frame["error"]
                    code = int(err.get("code", -1)) if isinstance(err, dict) else -1
                    msg = str(err.get("message", err)) if isinstance(err, dict) else str(err)
                    fut.set_exception(HermesRPCError(code, msg))
                else:
                    res = frame.get("result")
                    fut.set_result(res if isinstance(res, dict) else {"value": res})
            return

        # Event notification: {"jsonrpc": "2.0", "method": "event", "params": {"type": ..., "session_id": ..., "payload": ...}}
        if frame.get("method") == "event":
            params = frame.get("params") or {}
            ev_type = str(params.get("type") or "")
            sid = str(params.get("session_id") or "")
            payload = params.get("payload")
            if not isinstance(payload, dict):
                payload = {} if payload is None else {"value": payload}
            if ev_type == "gateway.ready":
                self._gateway_info = dict(payload)
                self._ready.set()
            await self._dispatch_event(ev_type, sid, payload)

    async def _dispatch_event(self, ev_type: str, sid: str, payload: dict[str, Any]) -> None:
        for cb in list(self._listeners):
            try:
                res = cb(ev_type, sid, payload)
                if asyncio.iscoroutine(res):
                    await res
            except Exception as exc:
                logger.warning("Hermes event listener failed on {}: {}", ev_type, exc)

    async def call(
        self,
        method: str,
        params: dict[str, Any] | None = None,
        *,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        """Send a JSON-RPC 2.0 request and await its result."""
        if self._closed:
            raise ConnectionError("Hermes client is closed")
        if not self._ready.is_set():
            await self.start()

        rid = uuid.uuid4().hex[:12]
        req_params = dict(params or {})
        if self.config.profile and "profile" not in req_params:
            req_params["profile"] = self.config.profile
        payload = {
            "jsonrpc": "2.0",
            "id": rid,
            "method": method,
            "params": req_params,
        }
        line = json.dumps(payload, ensure_ascii=False)
        loop = asyncio.get_running_loop()
        fut: asyncio.Future[dict[str, Any]] = loop.create_future()
        self._pending[rid] = fut
        try:
            async with self._write_lock:
                if self._ws is not None:
                    await self._ws.send(line)
                elif self._proc is not None and self._proc.stdin is not None:
                    self._proc.stdin.write((line + "\n").encode("utf-8"))
                    await self._proc.stdin.drain()
                else:
                    raise ConnectionError("No active Hermes transport")
            return await asyncio.wait_for(fut, timeout=timeout or self.config.rpc_timeout)
        except Exception:
            self._pending.pop(rid, None)
            raise
