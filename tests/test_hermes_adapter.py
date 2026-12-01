"""Tests for the Hermes Agent engine adapter (nanomuse.hermes_adapter)."""

from __future__ import annotations

import asyncio
import json
import sqlite3
from pathlib import Path
from typing import Any

from nanomuse.hermes_adapter.approvals import HermesApprovalBridge
from nanomuse.hermes_adapter.browser_vnc import HermesBrowserVnc, is_browser_tool
from nanomuse.hermes_adapter.channels import HermesChannelsBridge
from nanomuse.hermes_adapter.client import HermesClient, HermesClientConfig
from nanomuse.hermes_adapter.connections import HermesConnectionsBridge
from nanomuse.hermes_adapter.feed import HermesFeedBridge
from nanomuse.hermes_adapter.goals_cron import HermesGoalsCronBridge
from nanomuse.hermes_adapter.memory import HermesMemoryBridge
from nanomuse.hermes_adapter.sessions import HermesSessionBridge
from nanomuse.hermes_adapter.skills import HermesSkillsBridge
from nanomuse.server.events import EventBus, Timeline


class FakeHermesClient(HermesClient):
    """In-memory HermesClient stub for deterministic unit testing."""

    def __init__(self) -> None:
        super().__init__(HermesClientConfig(transport="stdio"))
        self.calls: list[tuple[str, dict[str, Any]]] = []
        self._ready.set()
        self._active_transport = "fake"

    async def start(self) -> None:
        self._closed = False
        self._ready.set()

    async def stop(self) -> None:
        self._closed = True
        self._ready.clear()

    async def call(
        self,
        method: str,
        params: dict[str, Any] | None = None,
        *,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        self.calls.append((method, dict(params or {})))
        if method == "session.create":
            return {"session_id": "hsess_001", "stored_session_id": "key_001"}
        if method == "prompt.submit":
            return {"status": "streaming"}
        if method == "approval.respond":
            return {"resolved": True}
        if method == "clarify.respond":
            return {"ok": True}
        return {"ok": True}

    async def emit_fake(self, ev_type: str, sid: str, payload: dict[str, Any]) -> None:
        await self._dispatch_event(ev_type, sid, payload)


def _seed_kanban_db(path: Path) -> None:
    con = sqlite3.connect(path)
    con.execute(
        """
        CREATE TABLE tasks (
            id TEXT PRIMARY KEY,
            title TEXT NOT NULL,
            body TEXT,
            status TEXT NOT NULL,
            created_by TEXT,
            created_at INTEGER NOT NULL,
            started_at INTEGER,
            completed_at INTEGER,
            workspace_kind TEXT NOT NULL DEFAULT 'scratch',
            project_id TEXT,
            result TEXT,
            goal_mode INTEGER NOT NULL DEFAULT 0
        )
        """
    )
    con.execute(
        """
        CREATE TABLE task_runs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            task_id TEXT NOT NULL,
            status TEXT NOT NULL,
            started_at INTEGER NOT NULL,
            ended_at INTEGER,
            outcome TEXT,
            summary TEXT,
            error TEXT
        )
        """
    )
    con.execute(
        "INSERT INTO tasks (id, title, body, status, created_by, created_at, goal_mode) "
        "VALUES ('t1', 'Ship Hermes UI', '- [ ] Phase 1\n- [x] Plan', 'todo', 'user', 1700000000, 1)"
    )
    con.execute(
        "INSERT INTO task_runs (task_id, status, started_at, ended_at, outcome, summary) "
        "VALUES ('t1', 'done', 1700000100, 1700000200, 'completed', 'Finished step 1')"
    )
    con.commit()
    con.close()


def test_session_streaming_approvals_and_live_vnc(tmp_path: Path) -> None:
    async def _run() -> None:
        client = FakeHermesClient()
        bus = EventBus()
        q = bus.subscribe()
        approvals = HermesApprovalBridge(client)
        browser = HermesBrowserVnc(display=":1")
        timelines: dict[str, Timeline] = {}
        statuses: list[tuple[str, str]] = []

        def get_tl(tid: str) -> Timeline:
            if tid not in timelines:
                timelines[tid] = Timeline(tid, tmp_path / f"{tid}.json")
            return timelines[tid]

        bridge = HermesSessionBridge(
            client=client,
            bus=bus,
            approvals=approvals,
            browser_vnc=browser,
            get_timeline=get_tl,
            on_status_change=lambda st, det, tid="main": statuses.append((st, det)),
        )

        await bridge.submit_prompt("main", "open example.com")
        assert bridge.thread_to_sid["main"] == "hsess_001"

        # Simulate browser tool call -> must emit LiveVnc browser open event
        await client.emit_fake(
            "tool.start",
            "hsess_001",
            {"name": "browser_navigate", "call_id": "c1", "args": {"url": "https://example.com"}},
        )
        assert browser.state.active is True
        assert browser.state.url == "https://example.com"

        # Simulate approval request -> decide -> calls approval.respond
        await client.emit_fake(
            "approval.request",
            "hsess_001",
            {"tool": "shell", "command": "rm -rf /tmp/test", "risk": "high"},
        )
        assert approvals.pending_count == 1
        aid = approvals.pending_views()[0]["id"]
        resolved = await approvals.decide(aid, approved=True, scope="session")
        assert resolved is not None
        assert ("approval.respond", {"session_id": "hsess_001", "choice": "allow_session", "all": False}) in client.calls

        # Simulate streaming text + completion
        await client.emit_fake("message.start", "hsess_001", {})
        await client.emit_fake("message.delta", "hsess_001", {"text": "Hello "})
        await client.emit_fake("message.delta", "hsess_001", {"text": "Hermes!"})
        await client.emit_fake("message.complete", "hsess_001", {"text": "Hello Hermes!"})

        tl = get_tl("main")
        assistant_evs = [e for e in tl.events if e.get("type") == "assistant"]
        assert len(assistant_evs) == 1
        assert assistant_evs[0]["text"] == "Hello Hermes!"
        assert statuses[-1][0] == "idle"

        # Verify stream_start, delta (with id), stream_end, and browser event reached the bus
        drained = []
        while not q.empty():
            drained.append(q.get_nowait())
        assert any(m.get("kind") == "stream_start" and m.get("id") for m in drained)
        assert any(m.get("kind") == "delta" and m.get("id") for m in drained)
        assert any(m.get("kind") == "stream_end" and m.get("id") for m in drained)
        assert any(m.get("kind") == "browser" and m.get("backend") == "vnc" for m in drained)
        bridge.close()

    asyncio.run(_run())


def test_goals_cron_feed_memory_skills_connections(tmp_path: Path) -> None:
    _seed_kanban_db(tmp_path / "kanban.db")
    (tmp_path / "cron").mkdir()
    (tmp_path / "cron" / "jobs.json").write_text(
        json.dumps([
            {
                "id": "job_morning",
                "name": "Morning Brief",
                "schedule": "0 7 * * *",
                "prompt": "Summarize overnight updates",
                "enabled": True,
                "next_run": "2026-11-30T07:00:00+07:00",
            }
        ]),
        encoding="utf-8",
    )
    (tmp_path / "hooks").mkdir()
    (tmp_path / "hooks" / "on-deploy.sh").write_text("#!/bin/sh\n", encoding="utf-8")

    gc = HermesGoalsCronBridge(tmp_path)
    goals = gc.list_goals()
    assert len(goals) == 1
    assert goals[0]["title"] == "Ship Hermes UI"
    assert len(goals[0]["steps"]) == 2

    created = gc.create_goal("New Goal", description="Test body", steps=["Step A"])
    assert created["title"] == "New Goal"
    assert gc.update_goal(created["id"], {"status": "completed"})["status"] == "completed"
    assert gc.delete_goal(created["id"]) is True

    reminders = gc.list_reminders()
    assert len(reminders) == 1
    assert reminders[0]["id"] == "job_morning"
    assert gc.upcoming()["next_pass"] == "2026-11-30T07:00:00+07:00"
    assert len(gc.triggers_view()["triggers"]) == 1

    # Feed
    feed = HermesFeedBridge(tmp_path).feed()
    assert any(item["source"] == "hermes-kanban" for item in feed)

    # Memory
    mem = HermesMemoryBridge(tmp_path)
    added = mem.add_memory("User prefers Indonesian replies", category="profile")
    assert added["category"] == "profile"
    assert len(mem.list_memories("Indonesian")) == 1
    assert mem.delete_memory(added["id"]) is True
    assert mem.list_memories("Indonesian") == []

    # Skills
    sk = HermesSkillsBridge(tmp_path)
    saved = sk.save_skill("---\nname: demo-skill\ndescription: Demo\n---\n# Body\n", name="demo-skill")
    assert saved["name"] == "demo-skill"
    assert sk.set_skill_enabled("demo-skill", False)["enabled"] is False
    assert sk.set_skill_enabled("demo-skill", True)["enabled"] is True
    assert sk.remove_skill("demo-skill") is True

    # Connections & secrets (names only, never values)
    (tmp_path / ".env").write_text("OPENAI_API_KEY=super-secret-value\nHERMES_PORT=9119\n", encoding="utf-8")
    conn = HermesConnectionsBridge(tmp_path)
    names = conn.secret_names()
    assert "OPENAI_API_KEY" in names
    assert all("super-secret-value" not in n for n in names)

    # Channels
    (tmp_path / "channel_directory.json").write_text(
        json.dumps({"platforms": {"telegram": {"enabled": True, "connected": True}}}),
        encoding="utf-8",
    )
    ch = HermesChannelsBridge(tmp_path).channels_view()
    assert any(c["id"] == "telegram" for c in ch["channels"])
    assert is_browser_tool("browser_navigate") is True
    assert is_browser_tool("shell") is False


def test_state_store_recent_tool_calls_and_feed_activity(tmp_path: Path):
    import sqlite3
    from nanomuse.hermes_adapter.state_store import HermesStateStore
    from nanomuse.hermes_adapter.feed import HermesFeedBridge

    db = tmp_path / "state.db"
    con = sqlite3.connect(db)
    con.execute(
        "CREATE TABLE sessions (id TEXT PRIMARY KEY, source TEXT, title TEXT, display_name TEXT, "
        "started_at REAL, ended_at REAL, last_activity_at REAL, message_count INTEGER, model TEXT, archived INTEGER)"
    )
    con.execute(
        "CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT, role TEXT, "
        "content TEXT, tool_call_id TEXT, tool_calls TEXT, tool_name TEXT, timestamp REAL, "
        "reasoning TEXT, reasoning_content TEXT)"
    )
    con.execute(
        "INSERT INTO sessions VALUES ('s1', 'web', 'Main', NULL, 1700000000, 1700000100, 1700000100, 2, 'gpt', 0)"
    )
    con.execute(
        "INSERT INTO messages (session_id, role, content, tool_calls, timestamp) VALUES (?, 'assistant', '', ?, ?)",
        (
            "s1",
            json.dumps([{"id": "call_1", "function": {"name": "browser_navigate", "arguments": json.dumps({"url": "https://google.com"})}}]),
            1700000050.0,
        ),
    )
    con.execute(
        "INSERT INTO messages (session_id, role, content, tool_call_id, tool_name, timestamp) VALUES (?, 'tool', ?, 'call_1', 'browser_navigate', ?)",
        ("s1", "Opened browser and loaded Google", 1700000051.0),
    )
    con.commit()
    con.close()

    store = HermesStateStore(tmp_path)
    calls = store.list_recent_tool_calls(limit=10)
    assert len(calls) == 1
    assert calls[0]["tool"] == "browser_navigate"
    assert calls[0]["title"] == "https://google.com"
    assert "Opened browser" in calls[0]["summary"]

    act = HermesFeedBridge(tmp_path).activity([], limit=10, tool_calls=calls)
    assert len(act["tool_calls"]) == 1
    assert any(e["event"] == "tool_call" for e in act["entries"])


def test_hermes_feed_posts_bridge_crud(tmp_path: Path):
    from nanomuse.hermes_adapter.feed import HermesFeedBridge

    fb = HermesFeedBridge(tmp_path)
    p = fb.add_feed_post(title="Ringkasan Riset", body="Temuan penting hari ini.", category="research", tags=["ai"])
    data = fb.feed_posts()
    assert len(data["posts"]) == 1
    assert data["posts"][0]["id"] == p["id"]

    liked = fb.toggle_like(p["id"])
    assert liked is not None and liked["liked"] is True

    updated = fb.set_feed_instructions("Fokus berita Linux", daily=True, time="07:45")
    assert updated["instructions"] == "Fokus berita Linux"
    assert updated["time"] == "07:45"

    assert fb.delete_feed_post(p["id"]) is True
    assert fb.feed_posts()["posts"] == []


def test_session_channel_detection_and_thread_meta(tmp_path: Path):
    from nanomuse.config import Settings
    from nanomuse.hermes_adapter.service import HermesMuseService
    from nanomuse.hermes_adapter.state_store import HermesStateStore, detect_session_channel

    assert detect_session_channel("telegram", "Alice") == "telegram"
    assert detect_session_channel("cron", "Morning Brief") == "cron"
    assert detect_session_channel("web", "Brainstorm") == "side_chats"
    assert detect_session_channel("", "[cron] Disk Check") == "cron"
    assert detect_session_channel(None, "telegram · 123456") == "telegram"
    assert detect_session_channel("", "Discord · general") == "discord"
    assert detect_session_channel("", "System") == "system"

    db = tmp_path / "state.db"
    con = sqlite3.connect(db)
    con.execute(
        "CREATE TABLE sessions (id TEXT PRIMARY KEY, source TEXT, title TEXT, display_name TEXT, "
        "started_at REAL, ended_at REAL, last_activity_at REAL, message_count INTEGER, model TEXT, archived INTEGER)"
    )
    con.execute(
        "CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT, role TEXT, "
        "content TEXT, tool_call_id TEXT, tool_calls TEXT, tool_name TEXT, timestamp REAL, "
        "reasoning TEXT, reasoning_content TEXT)"
    )
    con.executemany(
        "INSERT INTO sessions VALUES (?, ?, ?, NULL, ?, ?, ?, 2, 'gpt', 0)",
        [
            ("s_main", "web", "Main Chat", 1700000100, 1700000500, 1700000500),
            ("s_tg", "telegram", "Alice", 1700000100, 1700000400, 1700000400),
            ("s_cron", "", "[cron] Daily Digest", 1700000100, 1700000300, 1700000300),
            ("s_sys", "", "System", 1700000100, 1700000200, 1700000200),
        ],
    )
    con.commit()
    con.close()

    store = HermesStateStore(tmp_path)
    sessions = {s["id"]: s for s in store.list_sessions(limit=20)}
    assert sessions["s_main"]["channel"] == "side_chats"
    assert sessions["s_tg"]["channel"] == "telegram"
    assert sessions["s_tg"]["source"] == "telegram"
    assert sessions["s_cron"]["channel"] == "cron"
    assert sessions["s_cron"]["source"] == "cron"
    assert sessions["s_sys"]["channel"] == "system"

    settings = Settings()
    settings.data_dir = tmp_path / "data"
    svc = HermesMuseService(
        settings,
        client=FakeHermesClient(),
        client_config=HermesClientConfig(hermes_home=tmp_path, transport="stdio"),
    )
    metas = {m["id"]: m for m in (t.meta() for t in svc.visible_threads())}
    assert metas["main"]["channel"] == "side_chats"
    assert metas["main"]["source"] == "web"
    assert metas["h_s_tg"]["channel"] == "telegram"
    assert metas["h_s_tg"]["source"] == "telegram"
    assert metas["h_s_cron"]["channel"] == "cron"
    assert metas["h_s_cron"]["source"] == "cron"
    assert metas["h_s_cron"]["title"] == "[cron] Daily Digest"
    assert metas["h_s_sys"]["channel"] == "system"

    created = svc.create_thread("New Side Topic").meta()
    assert created["channel"] == "side_chats"
    assert created["source"] == "web"



