"""Bridge for nanoMuse FeedScreen & Activity backed by Hermes cron runs and kanban task runs."""

from __future__ import annotations

import json
import sqlite3
import uuid
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from nanomuse.logger import logger
from nanomuse.server.events import now_iso


def _ts_to_iso(val: Any) -> str:
    if isinstance(val, (int, float)) and val > 0:
        return datetime.fromtimestamp(val, tz=UTC).isoformat(timespec="seconds")
    if isinstance(val, str) and val.strip():
        return val.strip()
    return now_iso()


class HermesFeedBridge:
    """Reads recent Hermes cron executions and kanban runs for nanoMuse Feed & Activity."""

    def __init__(self, hermes_home: Path):
        self.hermes_home = hermes_home

    def _cron_runs(self, limit: int = 30) -> list[dict[str, Any]]:
        db_path = self.hermes_home / "cron" / "executions.db"
        if not db_path.is_file():
            return []
        items: list[dict[str, Any]] = []
        try:
            con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=3.0)
            con.row_factory = sqlite3.Row
            tables = [
                r[0]
                for r in con.execute(
                    "SELECT name FROM sqlite_master WHERE type='table'"
                ).fetchall()
            ]
            target = next((t for t in tables if "exec" in t or "run" in t), tables[0] if tables else None)
            if not target:
                con.close()
                return []
            cols = [r[1] for r in con.execute(f"PRAGMA table_info({target})").fetchall()]
            order_col = next((c for c in ("started_at", "created_at", "id") if c in cols), "rowid")
            rows = con.execute(f"SELECT * FROM {target} ORDER BY {order_col} DESC LIMIT ?", (limit,)).fetchall()
            for r in rows:
                d = dict(r)
                ts = _ts_to_iso(d.get("finished_at") or d.get("started_at") or d.get("created_at"))
                job = str(d.get("job_name") or d.get("job_id") or d.get("name") or "Scheduled task")
                status = str(d.get("status") or d.get("outcome") or "done")
                summary = str(d.get("summary") or d.get("output") or d.get("error") or f"Cron run ({status})")
                items.append({
                    "id": f"cron_{d.get('id', ts)}",
                    "ts": ts,
                    "kind": "background",
                    "thread": "main",
                    "title": f"{job} · {status}",
                    "text": summary[:600],
                    "source": "hermes-cron",
                })
            con.close()
        except Exception as exc:
            logger.debug("Reading Hermes cron executions.db failed: {}", exc)
        return items

    def _kanban_runs(self, limit: int = 20) -> list[dict[str, Any]]:
        db_path = self.hermes_home / "kanban.db"
        if not db_path.is_file():
            return []
        items: list[dict[str, Any]] = []
        try:
            con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=3.0)
            con.row_factory = sqlite3.Row
            rows = con.execute(
                "SELECT r.id, r.task_id, r.status, r.outcome, r.summary, r.error, r.started_at, r.ended_at, t.title "
                "FROM task_runs r LEFT JOIN tasks t ON t.id = r.task_id "
                "ORDER BY r.started_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            for r in rows:
                ts = _ts_to_iso(r["ended_at"] or r["started_at"])
                title = str(r["title"] or r["task_id"])
                status = str(r["outcome"] or r["status"] or "done")
                text = str(r["summary"] or r["error"] or f"Task run ({status})")
                items.append({
                    "id": f"krun_{r['id']}",
                    "ts": ts,
                    "kind": "goal",
                    "thread": "main",
                    "title": f"{title} · {status}",
                    "text": text[:600],
                    "source": "hermes-kanban",
                })
            con.close()
        except Exception as exc:
            logger.debug("Reading Hermes kanban task_runs failed: {}", exc)
        return items

    def feed(self, limit: int = 60) -> list[dict[str, Any]]:
        items = self._cron_runs(limit=limit) + self._kanban_runs(limit=limit)
        items.sort(key=lambda x: str(x.get("ts") or ""), reverse=True)
        return items[:limit]

    def activity(
        self,
        pending_approvals: list[dict[str, Any]],
        limit: int = 100,
        tool_calls: list[dict[str, Any]] | None = None,
        turns: list[dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        entries = [
            {
                "ts": item["ts"],
                "event": item["source"],
                "tool": item["kind"],
                "summary": f"{item['title']}: {item['text'][:180]}",
                "decision": "allow",
            }
            for item in self.feed(limit=limit)
        ]
        for tc in tool_calls or []:
            entries.append({
                "ts": str(tc.get("ts") or now_iso()),
                "event": "tool_call",
                "tool": str(tc.get("tool") or "tool"),
                "summary": str(tc.get("title") or tc.get("summary") or tc.get("tool") or "")[:200],
                "decision": "allow",
            })
        entries.sort(key=lambda x: str(x.get("ts") or ""), reverse=True)
        return {
            "entries": entries[:limit],
            "tool_calls": (tool_calls or [])[:limit],
            "turns": (turns or [])[:limit],
            "grants": [],
            "pending": pending_approvals,
            "ts": now_iso(),
        }

    # ------------------------------------------------------------------ Curated Feed Posts (~/.hermes/feed.db)
    @property
    def feed_db_path(self) -> Path:
        return self.hermes_home / "feed.db"

    def _connect_feed_db(self) -> sqlite3.Connection:
        self.feed_db_path.parent.mkdir(parents=True, exist_ok=True)
        con = sqlite3.connect(str(self.feed_db_path), timeout=5.0)
        con.row_factory = sqlite3.Row
        con.execute("PRAGMA journal_mode=WAL")
        con.execute("PRAGMA synchronous=NORMAL")
        con.executescript(
            """
            CREATE TABLE IF NOT EXISTS feed_posts (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                body TEXT NOT NULL,
                category TEXT NOT NULL DEFAULT 'summary',
                icon TEXT NOT NULL DEFAULT 'sparkles',
                tags_json TEXT NOT NULL DEFAULT '[]',
                source_thread TEXT NOT NULL DEFAULT '',
                source_prompt TEXT NOT NULL DEFAULT '',
                source_channel TEXT NOT NULL DEFAULT 'hermes',
                liked INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS feed_settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );
            """
        )
        return con

    @staticmethod
    def _row_to_post(row: sqlite3.Row) -> dict[str, Any]:
        try:
            tags = json.loads(row["tags_json"] or "[]")
            if not isinstance(tags, list):
                tags = []
        except json.JSONDecodeError:
            tags = []
        created = str(row["created_at"] or "")
        return {
            "id": str(row["id"]),
            "title": str(row["title"]),
            "body": str(row["body"]),
            "category": str(row["category"] or "summary"),
            "icon": str(row["icon"] or "sparkles"),
            "tags": [str(t) for t in tags],
            "source_thread": str(row["source_thread"] or ""),
            "source_prompt": str(row["source_prompt"] or ""),
            "source_channel": str(row["source_channel"] or "hermes"),
            "liked": bool(row["liked"]),
            "ts": created,
            "created_at": created,
        }

    def feed_posts(self, limit: int = 60) -> dict[str, Any]:
        con = self._connect_feed_db()
        try:
            rows = con.execute(
                "SELECT * FROM feed_posts WHERE archived = 0 ORDER BY created_at DESC LIMIT ?",
                (max(1, min(limit, 200)),),
            ).fetchall()
            posts = [self._row_to_post(r) for r in rows]
            srows = con.execute("SELECT key, value FROM feed_settings").fetchall()
            kv = {str(r["key"]): str(r["value"]) for r in srows}
            return {
                "instructions": kv.get("instructions", ""),
                "daily": kv.get("daily", "true").lower() in ("1", "true", "yes"),
                "time": kv.get("time", "08:00"),
                "auto_post_mode": kv.get("auto_post_mode", "off"),
                "generated_at": posts[0]["created_at"] if posts else None,
                "posts": posts,
            }
        finally:
            con.close()

    def set_feed_instructions(
        self,
        text: str | None = None,
        *,
        daily: bool | None = None,
        time: str | None = None,
    ) -> dict[str, Any]:
        ts = now_iso()
        updates: dict[str, str] = {}
        if text is not None:
            updates["instructions"] = text.strip()[:2000]
        if daily is not None:
            updates["daily"] = "true" if daily else "false"
        if time is not None:
            clean = time.strip()
            parts = clean.split(":")
            if len(parts) != 2 or not all(p.isdigit() for p in parts):
                raise ValueError("time must be HH:MM")
            hh, mm = int(parts[0]), int(parts[1])
            if not (0 <= hh <= 23 and 0 <= mm <= 59):
                raise ValueError("time must be HH:MM")
            updates["time"] = f"{hh:02d}:{mm:02d}"
        if updates:
            con = self._connect_feed_db()
            try:
                for k, v in updates.items():
                    con.execute(
                        "INSERT INTO feed_settings (key, value, updated_at) VALUES (?, ?, ?) "
                        "ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
                        (k, v, ts),
                    )
                con.commit()
            finally:
                con.close()
        return self.feed_posts()

    def toggle_like(self, post_id: str) -> dict[str, Any] | None:
        con = self._connect_feed_db()
        try:
            row = con.execute(
                "SELECT * FROM feed_posts WHERE id = ? AND archived = 0",
                (post_id,),
            ).fetchone()
            if row is None:
                return None
            new_val = 0 if row["liked"] else 1
            con.execute("UPDATE feed_posts SET liked = ? WHERE id = ?", (new_val, post_id))
            con.commit()
            updated = con.execute("SELECT * FROM feed_posts WHERE id = ?", (post_id,)).fetchone()
            return self._row_to_post(updated)
        finally:
            con.close()

    def delete_feed_post(self, post_id: str) -> bool:
        con = self._connect_feed_db()
        try:
            cur = con.execute(
                "UPDATE feed_posts SET archived = 1 WHERE id = ? AND archived = 0",
                (post_id,),
            )
            con.commit()
            return cur.rowcount > 0
        finally:
            con.close()

    def add_feed_post(
        self,
        *,
        title: str,
        body: str,
        category: str = "summary",
        tags: list[str] | None = None,
        source_prompt: str = "",
        source_channel: str = "hermes",
    ) -> dict[str, Any]:
        pid = f"fp_{uuid.uuid4().hex[:12]}"
        ts = now_iso()
        con = self._connect_feed_db()
        try:
            con.execute(
                """
                INSERT INTO feed_posts
                    (id, title, body, category, icon, tags_json, source_thread, source_prompt,
                     source_channel, liked, archived, created_at)
                VALUES (?, ?, ?, ?, 'sparkles', ?, '', ?, ?, 0, 0, ?)
                """,
                (
                    pid,
                    title.strip()[:160],
                    body.strip()[:4000],
                    category.strip() or "summary",
                    json.dumps(tags or [], ensure_ascii=False),
                    source_prompt.strip()[:300],
                    source_channel.strip() or "hermes",
                    ts,
                ),
            )
            con.commit()
            row = con.execute("SELECT * FROM feed_posts WHERE id = ?", (pid,)).fetchone()
            return self._row_to_post(row)
        finally:
            con.close()
