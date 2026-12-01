"""Drop-in ``MuseService`` subclass backed by the host Hermes Agent v0.20.0 runtime."""

from __future__ import annotations

import asyncio
import contextlib
import os
from typing import Any

from nanomuse.config import Settings
from nanomuse.hermes_adapter.approvals import HermesApprovalBridge
from nanomuse.hermes_adapter.browser_vnc import HermesBrowserVnc
from nanomuse.hermes_adapter.channels import HermesChannelsBridge
from nanomuse.hermes_adapter.client import HermesClient, HermesClientConfig
from nanomuse.hermes_adapter.connections import HermesConnectionsBridge
from nanomuse.hermes_adapter.feed import HermesFeedBridge
from nanomuse.hermes_adapter.goals_cron import HermesGoalsCronBridge
from nanomuse.hermes_adapter.memory import HermesMemoryBridge
from nanomuse.hermes_adapter.sessions import HermesSessionBridge
from nanomuse.hermes_adapter.skills import HermesSkillsBridge
from nanomuse.hermes_adapter.state_store import HermesStateStore, detect_session_channel
from nanomuse.llm.base import BaseLLM
from nanomuse.logger import logger
from nanomuse.server.events import MAIN_THREAD, Timeline, now_iso
from nanomuse.server.service import MuseService, Thread

HERMES_FEATURES: dict[str, bool] = {
    "cloud": True,
    "sync": True,
    "devices": True,
    "contacts": False,
    "calendar": False,
    "avatar_studio": False,
    "ideas": False,
    "live_vnc": True,
}


def hermes_engine_enabled(settings: Settings | None = None) -> bool:
    """Return True when ``NANOMUSE_ENGINE=hermes`` (or ``settings.engine == 'hermes'``)."""
    env_val = os.environ.get("NANOMUSE_ENGINE", "").strip().lower()
    if env_val:
        return env_val == "hermes"
    if settings is not None and getattr(settings, "engine", "native") == "hermes":
        return True
    return False


class HermesMuseService(MuseService):
    """Overrides agent execution, approvals, cron/kanban, memory, skills, and feed with Hermes."""

    def __init__(
        self,
        settings: Settings,
        llm: BaseLLM | None = None,
        *,
        client: HermesClient | None = None,
        client_config: HermesClientConfig | None = None,
    ):
        super().__init__(settings, llm=llm)
        self.engine = "hermes"
        self.hermes_config = client_config or HermesClientConfig()
        self.hermes_client = client or HermesClient(self.hermes_config)
        self.hermes_approvals = HermesApprovalBridge(self.hermes_client)
        self.hermes_browser = HermesBrowserVnc(display=self.hermes_config.vnc_display)
        self.hermes_sessions = HermesSessionBridge(
            client=self.hermes_client,
            bus=self.bus,
            approvals=self.hermes_approvals,
            browser_vnc=self.hermes_browser,
            get_timeline=self.timeline,
            on_status_change=self._set_hermes_status,
        )
        self.hermes_goals_cron = HermesGoalsCronBridge(
            self.hermes_config.hermes_home,
            hermes_bin=self.hermes_config.hermes_bin,
        )
        self.hermes_feed = HermesFeedBridge(self.hermes_config.hermes_home)
        self.hermes_memory = HermesMemoryBridge(self.hermes_config.hermes_home)
        self.hermes_skills = HermesSkillsBridge(self.hermes_config.hermes_home)
        self.hermes_channels = HermesChannelsBridge(
            self.hermes_config.hermes_home,
            hermes_bin=self.hermes_config.hermes_bin,
        )
        self.hermes_connections = HermesConnectionsBridge(self.hermes_config.hermes_home)
        self.hermes_state = HermesStateStore(self.hermes_config.hermes_home)
        self._hermes_status: dict[str, Any] = {"state": "idle", "detail": ""}
        self._bg_tasks: set[asyncio.Task[Any]] = set()
        self._hydrated_threads: set[str] = set()
        self._sync_hermes_threads(initial=True)

    def _sync_hermes_threads(self, *, initial: bool = False) -> None:
        """Populate ``self.threads`` from Hermes ``~/.hermes/state.db`` sessions."""
        remote = self.hermes_state.list_sessions(limit=40)
        if not remote:
            return
        if initial:
            # Drop stale native nanoMuse threads so only real Hermes sessions show up
            main_thread = self.threads.get(MAIN_THREAD)
            self.threads = {MAIN_THREAD: main_thread} if main_thread is not None else {}

        for idx, sess in enumerate(remote):
            stored_sid = sess["id"]
            tid = MAIN_THREAD if idx == 0 else f"h_{stored_sid}"
            source = str(sess.get("source") or "").strip()
            raw_title = str(sess.get("title") or "").strip()
            channel = str(sess.get("channel") or "").strip() or detect_session_channel(
                source, title=raw_title, session_id=stored_sid
            )
            effective_source = source or ("hermes" if channel == "side_chats" else channel)
            prefix_tag = f"[{effective_source}]"
            if effective_source in {"tui", "web", "hermes"} or channel in {"side_chats", "system"}:
                title = raw_title
            elif raw_title.lower().startswith(prefix_tag.lower()):
                title = raw_title
            else:
                title = f"{prefix_tag} {raw_title}"
            self.hermes_sessions.bind_stored_session(tid, stored_sid)

            existing = self.threads.get(tid)
            if existing is None:
                thread = self._make_thread(tid, title)
                thread.created_at = sess["created_at"]
                thread.updated_at = sess["updated_at"]
            else:
                thread = existing
                if tid != MAIN_THREAD:
                    thread.title = title
                elif raw_title:
                    thread.title = raw_title
                thread.updated_at = sess["updated_at"]

            thread.source = effective_source
            thread.channel = channel

            if tid not in self._hydrated_threads:
                events = self.hermes_state.load_events(stored_sid, tid, limit=300)
                if events:
                    thread.timeline.events = events
                    thread.timeline._index = {e["id"]: e for e in events}
                self._hydrated_threads.add(tid)

    def create_thread(self, title: str = "New chat") -> Thread:
        thread = super().create_thread(title)
        if not thread.source:
            thread.source = "web"
        if not thread.channel:
            thread.channel = detect_session_channel(thread.source, title=thread.title, session_id=thread.id)
        return thread

    def visible_threads(self) -> list[Thread]:
        self._sync_hermes_threads(initial=False)
        threads = list(self.threads.values())
        for t in threads:
            if not t.channel:
                t.channel = detect_session_channel(t.source, title=t.title, session_id=t.id)
            if not t.source:
                t.source = "hermes" if t.channel == "side_chats" else t.channel
        threads.sort(key=lambda t: (0 if t.id == MAIN_THREAD else 1, t.updated_at), reverse=False)
        main = [t for t in threads if t.id == MAIN_THREAD]
        others = sorted(
            (t for t in threads if t.id != MAIN_THREAD),
            key=lambda t: t.updated_at,
            reverse=True,
        )
        return main + others

    def timeline(self, thread_id: str) -> Timeline:
        thread = self.threads.get(thread_id)
        tl = thread.timeline if thread is not None else super().timeline(thread_id)
        if thread_id not in self._hydrated_threads:
            stored_sid = self.hermes_sessions.thread_to_stored_sid.get(thread_id)
            if stored_sid:
                events = self.hermes_state.load_events(stored_sid, thread_id, limit=300)
                if events:
                    tl.events = events
                    tl._index = {e["id"]: e for e in events}
                self._hydrated_threads.add(thread_id)
        return tl

    def _hermes_artifact_roots(self) -> list[tuple[str, Any]]:
        home = self.hermes_config.hermes_home
        return [
            ("hermes/images", home / "images"),
            ("hermes/audio_cache", home / "audio_cache"),
            ("hermes/cron-output", home / "cron" / "output"),
        ]

    def resolve_workspace_path(self, rel: str):
        clean = rel.lstrip("/")
        for prefix, root in self._hermes_artifact_roots():
            if clean.startswith(prefix + "/"):
                sub = clean[len(prefix) + 1 :]
                cand = (root / sub).resolve()
                root_res = root.resolve()
                if cand == root_res or root_res in cand.parents:
                    return cand
                raise ValueError("path outside Hermes artifact directory")
        return super().resolve_workspace_path(rel)

    def list_files(self, limit: int = 200) -> list[dict[str, Any]]:
        items = super().list_files(limit=limit)
        for prefix, root in self._hermes_artifact_roots():
            try:
                if not root.is_dir():
                    continue
                for p in sorted(root.rglob("*"), key=lambda x: x.stat().st_mtime if x.is_file() else 0, reverse=True):
                    if not p.is_file() or p.name.startswith("."):
                        continue
                    rel = f"{prefix}/{p.relative_to(root).as_posix()}"
                    st = p.stat()
                    items.append({
                        "path": rel,
                        "name": p.name,
                        "size": st.st_size,
                        "mtime": st.st_mtime,
                    })
                    if len(items) >= limit:
                        break
            except OSError:
                continue
        items.sort(key=lambda x: float(x.get("mtime") or 0), reverse=True)
        return items[:limit]

    def _spawn_bg(self, coro: Any, name: str) -> None:
        task = asyncio.create_task(coro, name=name)
        self._bg_tasks.add(task)
        task.add_done_callback(self._bg_tasks.discard)

    def _set_hermes_status(self, state: str, detail: str = "", thread_id: str = MAIN_THREAD) -> None:
        self._hermes_status = {"state": state, "detail": detail, "thread": thread_id}
        self.bus.publish({"kind": "status", "status": self._hermes_status})

    # ------------------------------------------------------------------ lifecycle
    async def start(self) -> None:
        self.starting = "connecting to Hermes"
        try:
            await self.hermes_client.start()
            logger.info(
                "HermesMuseService connected via {} (home={})",
                self.hermes_client.active_transport,
                self.hermes_config.hermes_home,
            )
        except Exception as exc:
            logger.warning("Hermes initial connect deferred ({}); will retry on first turn", exc)
        # MuseService's own steps — tools, the Cloud account and hub, conversation sync, the
        # goal scheduler. Overriding start() without them left the runtime out of the hub and
        # out of the account's conversation sync: the phone saw no `aorus` device to send a
        # turn to, and the web console never saw the phone's chat.
        self.starting = ""
        await super().start()

    async def stop(self) -> None:
        for t in list(self._bg_tasks):
            t.cancel()
        for t in list(self._bg_tasks):
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await t
        self._bg_tasks.clear()
        self.hermes_sessions.close()
        await self.hermes_client.stop()
        for thread in self.threads.values():
            thread.timeline.flush()
        self.starting = ""
        await super().stop()

    # ------------------------------------------------------------------ messaging & threads
    def send(
        self,
        thread_id: str,
        text: str,
        source: str = "user",
        label: str = "",
        files: list[str] | None = None,
        language: str = "",
        via: str = "",
        delivery: str = "",
    ) -> dict[str, Any]:
        text = text.strip()
        attachments = [self.attachment(path) for path in files or []]
        if not text and not attachments:
            raise ValueError("empty message")
        thread = self.threads.get(thread_id) or self._make_thread(thread_id, thread_id)
        thread.updated_at = now_iso()

        ev_data: dict[str, Any] = {"type": "user", "text": text, "thread": thread_id}
        if attachments:
            ev_data["files"] = [a.model_dump() for a in attachments]
        ev = thread.timeline.add(ev_data)
        self.bus.publish({"kind": "event", "event": ev})

        abs_files = [str(self.resolve_workspace_path(p)) for p in files or []]
        self._spawn_bg(
            self._run_prompt(thread, text, abs_files),
            name=f"hermes-prompt-{thread_id}",
        )
        return ev

    async def _run_prompt(self, thread: Thread, text: str, files: list[str]) -> None:
        try:
            await self.hermes_sessions.submit_prompt(
                thread.id,
                text,
                title=thread.title,
                files=files,
            )
        except Exception as exc:
            logger.warning("Hermes prompt failed on {}: {}", thread.id, exc)
            ev = thread.timeline.add({
                "type": "notice",
                "text": f"Hermes error: {exc}",
                "level": "error",
            })
            self.bus.publish({"kind": "event", "event": ev})
            self._set_hermes_status("error", str(exc)[:120])

    def stop_thread(self, thread_id: str) -> bool:
        if thread_id not in self.threads:
            return False
        self._spawn_bg(self.hermes_sessions.interrupt(thread_id), name=f"hermes-stop-{thread_id}")
        return True

    def rename_thread(self, thread_id: str, title: str) -> Thread | None:
        thread = super().rename_thread(thread_id, title)
        if thread is not None:
            self._spawn_bg(self.hermes_sessions.rename(thread_id, title), name=f"hermes-rename-{thread_id}")
        return thread

    def delete_thread(self, thread_id: str) -> bool:
        ok = super().delete_thread(thread_id)
        if ok:
            self._spawn_bg(self.hermes_sessions.delete(thread_id), name=f"hermes-del-{thread_id}")
        return ok

    # ------------------------------------------------------------------ approvals
    def decide(
        self,
        approval_id: str,
        approved: bool,
        scope: str = "once",
        reason: str = "",
    ) -> bool:
        if approval_id in {p["id"] for p in self.hermes_approvals.pending_views()}:
            self._spawn_bg(
                self._resolve_approval(approval_id, approved=approved, scope=scope, reason=reason),
                name=f"hermes-approve-{approval_id}",
            )
            return True
        return super().decide(approval_id, approved, scope=scope, reason=reason)

    async def _resolve_approval(
        self, approval_id: str, *, approved: bool, scope: str, reason: str
    ) -> None:
        item = await self.hermes_approvals.decide(
            approval_id, approved=approved, scope=scope, reason=reason
        )
        if item is not None:
            tl = self.timeline(item.thread_id)
            updated = tl.update(
                item.event_id,
                status="approved" if approved else "denied",
                decision=scope if approved else "deny",
            )
            if updated:
                self.bus.publish({"kind": "event", "event": updated})
            if self.hermes_approvals.pending_count == 0:
                self._set_hermes_status("working", "Resuming…")

    def forget_approvals(self) -> None:
        self._spawn_bg(self.hermes_approvals.forget_all(), name="hermes-forget-approvals")

    def pending_count(self) -> int:
        return self.hermes_approvals.pending_count

    # ------------------------------------------------------------------ skills
    def skills_view(self) -> dict[str, Any]:
        return self.hermes_skills.skills_view()

    def skill_view(self, name: str) -> dict[str, Any] | None:
        return self.hermes_skills.skill_view(name)

    def save_skill(self, content: str, name: str = "") -> dict[str, Any]:
        saved = self.hermes_skills.save_skill(content, name=name)
        self._publish_skills()
        return saved

    def remove_skill(self, name: str) -> bool:
        ok = self.hermes_skills.remove_skill(name)
        if ok:
            self._publish_skills()
        return ok

    def set_skill_enabled(self, name: str, enabled: bool) -> dict[str, Any] | None:
        info = self.hermes_skills.set_skill_enabled(name, enabled)
        if info is not None:
            self._publish_skills()
        return info

    # ------------------------------------------------------------------ feed, activity, upcoming, triggers
    def feed(self, limit: int = 60) -> list[dict[str, Any]]:
        return self.hermes_feed.feed(limit=limit)

    def feed_posts(self) -> dict[str, Any]:
        return self.hermes_feed.feed_posts()

    def set_feed_instructions(
        self, text: str | None = None, *, daily: bool | None = None, time: str | None = None
    ) -> dict[str, Any]:
        data = self.hermes_feed.set_feed_instructions(text, daily=daily, time=time)
        self.bus.publish({"kind": "feed_posts"})
        return data

    def delete_feed_post(self, post_id: str) -> bool:
        ok = self.hermes_feed.delete_feed_post(post_id)
        if ok:
            self.bus.publish({"kind": "feed_posts"})
        return ok

    def like_feed_post(self, post_id: str) -> dict[str, Any] | None:
        post = self.hermes_feed.toggle_like(post_id)
        if post is not None:
            self.bus.publish({"kind": "feed_posts"})
        return post

    async def write_feed_posts(self, n: int = 3) -> dict[str, Any]:
        instructions = self.hermes_feed.feed_posts().get("instructions") or ""
        prompt = (
            f"Gunakan tool muse_feed_generate_batch(count={max(1, min(n, 5))}) atau muse_feed_post "
            f"untuk menulis {max(1, min(n, 5))} kartu Feed baru yang ringkas dan bermanfaat."
            + (f" Ikuti instruksi Feed pengguna: {instructions}" if instructions else "")
        )
        try:
            proc = await asyncio.create_subprocess_exec(
                self.hermes_config.hermes_bin,
                "chat",
                "-q",
                prompt,
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
            )
            await asyncio.wait_for(proc.communicate(), timeout=90.0)
        except Exception as exc:
            logger.warning("Hermes write_feed_posts via CLI failed: {}", exc)
        self.bus.publish({"kind": "feed_posts"})
        return self.hermes_feed.feed_posts()

    def activity(self, n: int = 100) -> dict[str, Any]:
        stored = self.hermes_state.list_recent_tool_calls(limit=n)
        session_to_thread = {
            sid: tid
            for tid, sid in getattr(self.hermes_sessions, "_thread_to_session", {}).items()
        }
        merged: list[dict[str, Any]] = []
        seen: set[str] = set()

        for tc in stored:
            key = str(tc.get("call_id") or tc.get("id") or "")
            if key and key in seen:
                continue
            if key:
                seen.add(key)
            sid = str(tc.get("session_id") or "")
            item = dict(tc)
            item["thread_id"] = session_to_thread.get(sid, f"h_{sid}" if sid else MAIN_THREAD)
            merged.append(item)

        for thread in self.visible_threads():
            for ev in reversed(thread.timeline.events):
                if ev.get("type") != "tool":
                    continue
                key = str(ev.get("call_id") or ev.get("id") or "")
                if key and key in seen:
                    continue
                if key:
                    seen.add(key)
                tname = str(ev.get("tool") or "tool")
                summary = str(ev.get("summary") or "").strip()
                output = str(ev.get("output") or "").strip()
                merged.append({
                    "id": str(ev.get("id") or key),
                    "call_id": str(ev.get("call_id") or ""),
                    "ts": str(ev.get("ts") or now_iso()),
                    "thread_id": thread.id,
                    "session_title": thread.title,
                    "tool": tname,
                    "title": summary[:120] if summary else tname,
                    "summary": (output.splitlines()[0].strip() if output else summary)[:240],
                    "output": output[:500],
                    "status": str(ev.get("status") or "ok"),
                })

        merged.sort(key=lambda x: str(x.get("ts") or ""), reverse=True)

        stored_turns = self.hermes_state.list_recent_activity_turns(limit=n)
        merged_turns: list[dict[str, Any]] = []
        seen_turns: set[str] = set()
        for t in stored_turns:
            tid_key = str(t.get("id") or "")
            if tid_key in seen_turns:
                continue
            seen_turns.add(tid_key)
            sid = str(t.get("session_id") or "")
            mapped_tid = session_to_thread.get(sid, f"h_{sid}" if sid else MAIN_THREAD)
            item = dict(t)
            item["thread_id"] = mapped_tid
            merged_turns.append(item)
        merged_turns.sort(key=lambda x: str(x.get("ts") or ""), reverse=True)

        return self.hermes_feed.activity(
            self.hermes_approvals.pending_views(),
            limit=n,
            tool_calls=merged[:n],
            turns=merged_turns[:n],
        )

    def upcoming(self) -> dict[str, Any]:
        return self.hermes_goals_cron.upcoming()

    def triggers_view(self) -> dict[str, Any]:
        return self.hermes_goals_cron.triggers_view()

    def browser_backend(self) -> str:
        return "vnc"

    # ------------------------------------------------------------------ snapshot
    def state(self) -> dict[str, Any]:
        base = super().state()
        base["engine"] = "hermes"
        base["features"] = dict(HERMES_FEATURES)
        base["status"] = dict(self._hermes_status)
        base["goals"] = self.hermes_goals_cron.list_goals()
        base["pending_approvals"] = [
            ev
            for t in self.visible_threads()
            for ev in t.timeline.events
            if ev.get("type") == "approval" and ev.get("status") == "pending"
        ]
        # Keep onboarding dismissed in Hermes mode so users jump straight into chat
        if isinstance(base.get("settings"), dict):
            base["settings"]["onboarded"] = True
            base["settings"]["engine"] = "hermes"
            base["settings"]["hermes"] = {
                "connected": self.hermes_client.connected,
                "transport": self.hermes_client.active_transport,
                "model": self.hermes_connections.model_summary(),
                "gateway_running": self.hermes_channels.gateway_running(),
            }
        return base
