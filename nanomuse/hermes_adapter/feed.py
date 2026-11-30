"""Bridge for nanoMuse FeedScreen & Activity backed by Hermes cron runs and kanban task runs."""

from __future__ import annotations

import sqlite3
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
