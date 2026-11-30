"""Session, streaming, and timeline bridge between nanoMuse threads and Hermes ``tui_gateway``."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any

from nanomuse.hermes_adapter.approvals import HermesApprovalBridge
from nanomuse.hermes_adapter.browser_vnc import HermesBrowserVnc
from nanomuse.hermes_adapter.client import HermesClient
from nanomuse.logger import logger
from nanomuse.server.events import MAIN_THREAD, STOPPED_NOTICE, EventBus, Timeline, new_id, now_iso


@dataclass
class ActiveStream:
    thread_id: str
    event_id: str
    text: str = ""
    thinking: str = ""


class HermesSessionBridge:
    """Translates Hermes ``tui_gateway`` sessions/events into nanoMuse timelines & WS broadcasts."""

    def __init__(
        self,
        client: HermesClient,
        bus: EventBus,
        approvals: HermesApprovalBridge,
        browser_vnc: HermesBrowserVnc,
        get_timeline: Any,
        on_status_change: Any,
    ):
        self._client = client
        self._bus = bus
        self._approvals = approvals
        self._browser_vnc = browser_vnc
        self._get_timeline = get_timeline
        self._on_status_change = on_status_change

        self.thread_to_sid: dict[str, str] = {}
        self.sid_to_thread: dict[str, str] = {}
        self.thread_to_stored_sid: dict[str, str] = {}
        self._streams: dict[str, ActiveStream] = {}
        self._open_tools: dict[tuple[str, str], str] = {}
        self._last_interim: dict[str, str] = {}
        self._unsubscribe = self._client.on_event(self._handle_hermes_event)

    def close(self) -> None:
        if self._unsubscribe:
            self._unsubscribe()
            self._unsubscribe = None

    def bind_session(self, thread_id: str, session_id: str) -> None:
        self.thread_to_sid[thread_id] = session_id
        self.sid_to_thread[session_id] = thread_id

    def bind_stored_session(self, thread_id: str, stored_session_id: str) -> None:
        self.thread_to_stored_sid[thread_id] = stored_session_id

    async def ensure_session(self, thread_id: str, title: str = "") -> str:
        existing = self.thread_to_sid.get(thread_id)
        if existing:
            return existing
        stored = self.thread_to_stored_sid.get(thread_id)
        if stored:
            try:
                res = await self._client.call("session.resume", {"session_id": stored}, timeout=20.0)
                sid = str(res.get("session_id") or "")
                if sid:
                    self.bind_session(thread_id, sid)
                    return sid
            except Exception as exc:
                logger.debug("Hermes session.resume({}) failed ({}); creating new", stored, exc)
        params: dict[str, Any] = {}
        if title and thread_id != MAIN_THREAD:
            params["title"] = title
        res = await self._client.call("session.create", params)
        sid = str(res.get("session_id") or "")
        if not sid:
            raise RuntimeError("Hermes session.create returned no session_id")
        self.bind_session(thread_id, sid)
        return sid

    async def list_remote_sessions(self, limit: int = 40) -> list[dict[str, Any]]:
        try:
            res = await self._client.call("session.list", {"limit": limit}, timeout=10.0)
            sessions = res.get("sessions")
            return sessions if isinstance(sessions, list) else []
        except Exception as exc:
            logger.debug("Hermes session.list failed: {}", exc)
            return []

    async def submit_prompt(
        self,
        thread_id: str,
        text: str,
        *,
        title: str = "",
        files: list[str] | None = None,
    ) -> None:
        sid = await self.ensure_session(thread_id, title=title)
        self._on_status_change("working", "Thinking…", thread_id)
        for rel in files or []:
            try:
                await self._client.call("file.attach", {"session_id": sid, "path": rel})
            except Exception as exc:
                logger.debug("Hermes file.attach skipped for {}: {}", rel, exc)
        await self._client.call("prompt.submit", {"session_id": sid, "text": text})

    async def interrupt(self, thread_id: str) -> bool:
        sid = self.thread_to_sid.get(thread_id)
        if not sid:
            return False
        try:
            await self._client.call("session.interrupt", {"session_id": sid}, timeout=10.0)
        except Exception as exc:
            logger.debug("Hermes session.interrupt failed: {}", exc)
            return False
        self._finalize_stream(thread_id)
        tl: Timeline = self._get_timeline(thread_id)
        ev = tl.add({"type": "notice", "text": STOPPED_NOTICE})
        self._bus.publish({"kind": "event", "event": ev})
        self._on_status_change("idle", "", thread_id)
        return True

    async def rename(self, thread_id: str, title: str) -> None:
        sid = self.thread_to_sid.get(thread_id)
        if not sid:
            return
        try:
            await self._client.call("session.title", {"session_id": sid, "title": title}, timeout=10.0)
        except Exception as exc:
            logger.debug("Hermes session.title failed: {}", exc)

    async def delete(self, thread_id: str) -> None:
        sid = self.thread_to_sid.pop(thread_id, None)
        if sid:
            self.sid_to_thread.pop(sid, None)
            try:
                await self._client.call("session.delete", {"session_id": sid}, timeout=10.0)
            except Exception as exc:
                logger.debug("Hermes session.delete failed: {}", exc)

    def _ensure_stream(self, thread_id: str) -> ActiveStream:
        stream = self._streams.get(thread_id)
        if stream is not None:
            return stream
        eid = new_id("a")
        stream = ActiveStream(thread_id=thread_id, event_id=eid)
        self._streams[thread_id] = stream
        self._bus.publish({
            "kind": "stream_start",
            "thread": thread_id,
            "id": eid,
            "ts": now_iso(),
        })
        return stream

    def _discard_stream(self, thread_id: str) -> str:
        """Close any in-progress live stream without emitting a duplicate assistant bubble."""
        stream = self._streams.pop(thread_id, None)
        if stream is None:
            return ""
        self._bus.publish({
            "kind": "stream_end",
            "thread": thread_id,
            "id": stream.event_id,
            "discard": True,
        })
        return stream.thinking.strip()

    def _finalize_stream(self, thread_id: str, final_text: str | None = None) -> None:
        stream = self._streams.pop(thread_id, None)
        last_interim = self._last_interim.pop(thread_id, "")
        text = (
            final_text.strip()
            if final_text is not None and final_text.strip()
            else (stream.text.strip() if stream else "")
        )
        # Avoid duplicating a reply that was already emitted verbatim by message.interim
        is_dup = bool(text and last_interim and text == last_interim)
        if stream is not None:
            end: dict[str, Any] = {
                "kind": "stream_end",
                "thread": thread_id,
                "id": stream.event_id,
            }
            if not text or is_dup:
                end["discard"] = True
            self._bus.publish(end)

        if is_dup or (not text and not (stream and stream.thinking.strip())):
            return

        tl: Timeline = self._get_timeline(thread_id)
        ev_data: dict[str, Any] = {
            "id": stream.event_id if stream else new_id("a"),
            "type": "assistant",
            "text": text,
        }
        if stream and stream.thinking.strip():
            ev_data["reasoning"] = stream.thinking.strip()
        ev = tl.add(ev_data)
        self._bus.publish({"kind": "event", "event": ev})

    async def _handle_hermes_event(
        self, ev_type: str, sid: str, payload: dict[str, Any]
    ) -> None:
        thread_id = self.sid_to_thread.get(sid, MAIN_THREAD)

        if ev_type == "message.start":
            self._on_status_change("working", "Writing…", thread_id)
            self._ensure_stream(thread_id)
            return

        if ev_type == "message.delta":
            delta = str(payload.get("text") or payload.get("delta") or "")
            if not delta:
                return
            stream = self._ensure_stream(thread_id)
            stream.text += delta
            self._bus.publish({
                "kind": "delta",
                "thread": thread_id,
                "id": stream.event_id,
                "text": delta,
            })
            return

        if ev_type == "thinking.delta":
            # Hermes thinking_callback emits transient TUI spinner labels (kaomoji + verb),
            # not model reasoning tokens. Update the live status line without appending to thinking.
            label = str(payload.get("text") or payload.get("delta") or "").strip()
            if label:
                self._on_status_change("working", label[:80], thread_id)
            return

        if ev_type == "reasoning.delta":
            delta = str(payload.get("text") or payload.get("delta") or "")
            if not delta:
                return
            stream = self._ensure_stream(thread_id)
            stream.thinking += delta
            self._bus.publish({
                "kind": "reasoning_delta",
                "thread": thread_id,
                "id": stream.event_id,
                "text": delta,
            })
            return

        if ev_type in {"message.complete", "turn.complete", "prompt.complete"}:
            final_text = str(payload.get("text") or payload.get("content") or "")
            self._finalize_stream(thread_id, final_text or None)
            self._on_status_change("idle", "", thread_id)
            return

        if ev_type == "message.interim":
            text = str(payload.get("text") or "").strip()
            reasoning = self._discard_stream(thread_id)
            if text:
                self._last_interim[thread_id] = text
                tl: Timeline = self._get_timeline(thread_id)
                ev_data: dict[str, Any] = {"type": "assistant", "text": text}
                if reasoning:
                    ev_data["reasoning"] = reasoning
                ev = tl.add(ev_data)
                self._bus.publish({"kind": "event", "event": ev})
            return

        if ev_type in {"tool.start", "tool.call"}:
            self._discard_stream(thread_id)
            tool_name = str(payload.get("name") or payload.get("tool") or "tool")
            call_id = str(payload.get("tool_id") or payload.get("call_id") or payload.get("id") or new_id("tc"))
            args = payload.get("args") or payload.get("arguments") or {}
            summary = str(payload.get("context") or payload.get("summary") or "").strip()
            tl: Timeline = self._get_timeline(thread_id)
            ev = tl.add({
                "type": "tool",
                "tool": tool_name,
                "call_id": call_id,
                "summary": summary,
                "args": args if isinstance(args, dict) else {"raw": str(args)},
                "status": "running",
            })
            self._open_tools[(thread_id, call_id)] = ev["id"]
            self._bus.publish({"kind": "event", "event": ev})
            self._on_status_change("working", summary or f"Running {tool_name}…", thread_id)

            browser_ev = self._browser_vnc.on_tool_event(
                thread_id, tool_name, args if isinstance(args, dict) else None
            )
            if browser_ev is not None:
                self._bus.publish(browser_ev)
            return

        if ev_type in {"tool.complete", "tool.result"}:
            tool_name = str(payload.get("name") or payload.get("tool") or "tool")
            call_id = str(payload.get("tool_id") or payload.get("call_id") or payload.get("id") or "")
            raw_res = payload.get("result") if "result" in payload else payload.get("output")
            error = str(payload.get("error") or "")
            if isinstance(raw_res, dict):
                if not error and raw_res.get("error"):
                    error = str(raw_res.get("error"))
                output = str(raw_res.get("output") or raw_res.get("stdout") or raw_res.get("content") or raw_res)
            else:
                output = "" if raw_res is None else str(raw_res)
            summary = str(payload.get("summary") or "").strip()
            status = "error" if error else "ok"
            tl: Timeline = self._get_timeline(thread_id)
            ev_id = self._open_tools.pop((thread_id, call_id), None)
            if ev_id:
                patch: dict[str, Any] = {
                    "status": status,
                    "output": output[:4000],
                    "error": error[:1000] if error else "",
                }
                if summary:
                    patch["summary"] = summary
                updated = tl.update(ev_id, **patch)
                if updated:
                    self._bus.publish({"kind": "update", "event": updated})
            else:
                ev = tl.add({
                    "type": "tool",
                    "tool": tool_name,
                    "call_id": call_id or new_id("tc"),
                    "summary": summary,
                    "status": status,
                    "output": output[:4000],
                    "error": error[:1000] if error else "",
                })
                self._bus.publish({"kind": "event", "event": ev})
            return

        if ev_type == "browser.progress":
            browser_ev = self._browser_vnc.on_browser_progress(thread_id, payload)
            self._bus.publish(browser_ev)
            return

        if ev_type in {"approval.request", "clarify.request", "sudo.request"}:
            kind = ev_type.split(".", 1)[0]
            _, card_ev = self._approvals.register_approval(
                session_id=sid,
                thread_id=thread_id,
                payload=payload,
                kind=kind,
            )
            tl: Timeline = self._get_timeline(thread_id)
            added = tl.add(card_ev)
            self._bus.publish({"kind": "event", "event": added})
            self._on_status_change("waiting", "Waiting for approval", thread_id)
            return

        if ev_type in {"approval.expire", "clarify.expire", "sudo.expire"}:
            req_id = str(payload.get("request_id") or "")
            expired = self._approvals.expire_by_request_id(req_id)
            if expired:
                tl: Timeline = self._get_timeline(expired.thread_id)
                updated = tl.update(expired.event_id, status="expired")
                if updated:
                    self._bus.publish({"kind": "update", "event": updated})
            return

        if ev_type in {"control.error", "turn.error"}:
            msg = str(payload.get("message") or payload.get("error") or "Hermes error")
            self._finalize_stream(thread_id)
            tl: Timeline = self._get_timeline(thread_id)
            ev = tl.add({"type": "notice", "text": msg, "level": "error"})
            self._bus.publish({"kind": "event", "event": ev})
            self._on_status_change("error", msg[:120], thread_id)
            return
