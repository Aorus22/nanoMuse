"""Bridge for Goals (Hermes Kanban), Reminders/Upcoming (Hermes Cron), and Triggers (Hermes Hooks)."""

from __future__ import annotations

import json
import sqlite3
import subprocess
import time
import uuid
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from nanomuse.logger import logger
from nanomuse.server.events import now_iso

_KANBAN_TO_GOAL_STATUS = {
    "todo": "active",
    "in_progress": "active",
    "running": "active",
    "triage": "active",
    "blocked": "paused",
    "paused": "paused",
    "done": "completed",
    "completed": "completed",
    "cancelled": "cancelled",
}
_GOAL_TO_KANBAN_STATUS = {
    "active": "todo",
    "paused": "blocked",
    "completed": "done",
    "cancelled": "cancelled",
}


def _ts_to_iso(val: Any) -> str:
    if isinstance(val, (int, float)) and val > 0:
        return datetime.fromtimestamp(val, tz=UTC).isoformat(timespec="seconds")
    if isinstance(val, str) and val.strip():
        return val.strip()
    return now_iso()


class HermesGoalsCronBridge:
    """Maps nanoMuse Goals, Reminders, Upcoming, and Triggers onto host Hermes stores & CLI."""

    def __init__(self, hermes_home: Path, hermes_bin: str = "hermes"):
        self.hermes_home = hermes_home
        self.hermes_bin = hermes_bin

    @property
    def kanban_db(self) -> Path:
        return self.hermes_home / "kanban.db"

    @property
    def cron_dir(self) -> Path:
        return self.hermes_home / "cron"

    @property
    def cron_jobs_file(self) -> Path:
        return self.cron_dir / "jobs.json"

    @property
    def cron_exec_db(self) -> Path:
        return self.cron_dir / "executions.db"

    @property
    def hooks_dir(self) -> Path:
        return self.hermes_home / "hooks"

    # ------------------------------------------------------------------ CLI helper
    def _run_cli(self, *args: str, timeout: float = 15.0) -> tuple[int, str]:
        try:
            proc = subprocess.run(
                [self.hermes_bin, *args],
                capture_output=True,
                text=True,
                timeout=timeout,
                check=False,
            )
            return proc.returncode, (proc.stdout or proc.stderr or "").strip()
        except Exception as exc:
            logger.debug("Hermes CLI {} failed: {}", args, exc)
            return 1, str(exc)

    # ------------------------------------------------------------------ Goals <-> Kanban
    def _connect_kanban(self, *, readonly: bool = True) -> sqlite3.Connection | None:
        try:
            if not self.kanban_db.is_file():
                return None
        except OSError:
            return None
        uri = f"file:{self.kanban_db}?mode=ro" if readonly else f"file:{self.kanban_db}"
        con = sqlite3.connect(uri, uri=True, timeout=5.0)
        con.row_factory = sqlite3.Row
        return con

    def _row_to_goal(self, row: sqlite3.Row) -> dict[str, Any]:
        raw_status = str(row["status"] or "todo").lower()
        goal_status = _KANBAN_TO_GOAL_STATUS.get(raw_status, "active")
        body = str(row["body"] or "")
        steps: list[dict[str, Any]] = []
        for idx, line in enumerate(body.splitlines()):
            s = line.strip()
            if s.startswith(("- [ ] ", "- [x] ", "- [X] ")):
                done = s[3].lower() == "x"
                steps.append({
                    "index": idx,
                    "title": s[6:].strip(),
                    "status": "done" if done else "pending",
                    "note": "",
                })
        return {
            "id": str(row["id"]),
            "title": str(row["title"] or ""),
            "description": body,
            "status": goal_status,
            "category": str(row["project_id"] or ""),
            "due": "",
            "check_in": "",
            "steps": steps,
            "notes": [str(row["result"])] if row["result"] else [],
            "proposal": None,
            "created_at": _ts_to_iso(row["created_at"]),
            "updated_at": _ts_to_iso(row["completed_at"] or row["started_at"] or row["created_at"]),
            "source": "hermes-kanban",
        }

    def list_goals(self, limit: int = 200) -> list[dict[str, Any]]:
        con = self._connect_kanban(readonly=True)
        if con is None:
            return []
        try:
            rows = con.execute(
                "SELECT id, title, body, status, project_id, result, created_at, started_at, completed_at "
                "FROM tasks ORDER BY created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [self._row_to_goal(r) for r in rows]
        except Exception as exc:
            logger.debug("Reading Hermes kanban.db failed: {}", exc)
            return []
        finally:
            con.close()

    def get_goal(self, goal_id: str) -> dict[str, Any] | None:
        con = self._connect_kanban(readonly=True)
        if con is None:
            return None
        try:
            row = con.execute(
                "SELECT id, title, body, status, project_id, result, created_at, started_at, completed_at "
                "FROM tasks WHERE id = ?",
                (goal_id,),
            ).fetchone()
            return self._row_to_goal(row) if row else None
        except Exception as exc:
            logger.debug("Reading Hermes kanban task {} failed: {}", goal_id, exc)
            return None
        finally:
            con.close()

    def create_goal(
        self,
        title: str,
        *,
        description: str = "",
        steps: list[str] | None = None,
        category: str = "",
        check_in: str = "",
    ) -> dict[str, Any]:
        body_parts = [description.strip()] if description.strip() else []
        for st in steps or []:
            if st.strip():
                body_parts.append(f"- [ ] {st.strip()}")
        body = "\n".join(body_parts)
        task_id = f"task_{uuid.uuid4().hex[:10]}"
        now_s = int(time.time())

        con = self._connect_kanban(readonly=False)
        if con is not None:
            try:
                con.execute(
                    "INSERT INTO tasks (id, title, body, status, created_by, created_at, workspace_kind, project_id, goal_mode) "
                    "VALUES (?, ?, ?, 'todo', 'nanomuse-ui', ?, 'scratch', ?, 1)",
                    (task_id, title.strip(), body, now_s, category.strip() or None),
                )
                con.commit()
            finally:
                con.close()

        if check_in.strip():
            self.create_reminder(
                text=f"Check-in on goal: {title.strip()}",
                repeat=check_in.strip(),
            )
        return self.get_goal(task_id) or {
            "id": task_id,
            "title": title.strip(),
            "description": body,
            "status": "active",
            "category": category.strip(),
            "due": "",
            "check_in": check_in.strip(),
            "steps": [{"index": i, "title": s, "status": "pending", "note": ""} for i, s in enumerate(steps or [])],
            "notes": [],
            "proposal": None,
            "created_at": now_iso(),
            "updated_at": now_iso(),
        }

    def update_goal(self, goal_id: str, patch: dict[str, Any]) -> dict[str, Any] | None:
        con = self._connect_kanban(readonly=False)
        if con is None:
            return None
        try:
            sets: list[str] = []
            vals: list[Any] = []
            if patch.get("title") is not None:
                sets.append("title = ?")
                vals.append(str(patch["title"]).strip())
            if patch.get("description") is not None:
                sets.append("body = ?")
                vals.append(str(patch["description"]))
            if patch.get("status") is not None:
                kstatus = _GOAL_TO_KANBAN_STATUS.get(str(patch["status"]).lower(), "todo")
                sets.append("status = ?")
                vals.append(kstatus)
                if kstatus == "done":
                    sets.append("completed_at = ?")
                    vals.append(int(time.time()))
            if patch.get("note"):
                sets.append("result = ?")
                vals.append(str(patch["note"]))
            if sets:
                vals.append(goal_id)
                con.execute(f"UPDATE tasks SET {', '.join(sets)} WHERE id = ?", vals)
                con.commit()
        finally:
            con.close()
        return self.get_goal(goal_id)

    def delete_goal(self, goal_id: str) -> bool:
        con = self._connect_kanban(readonly=False)
        if con is None:
            return False
        try:
            cur = con.execute("DELETE FROM tasks WHERE id = ?", (goal_id,))
            con.commit()
            return cur.rowcount > 0
        finally:
            con.close()

    # ------------------------------------------------------------------ Reminders <-> Cron
    def _read_cron_jobs(self) -> list[dict[str, Any]]:
        if not self.cron_jobs_file.is_file():
            return []
        try:
            raw = json.loads(self.cron_jobs_file.read_text("utf-8"))
        except (OSError, json.JSONDecodeError):
            return []
        if isinstance(raw, list):
            return [j for j in raw if isinstance(j, dict)]
        if isinstance(raw, dict):
            jobs = raw.get("jobs")
            if isinstance(jobs, list):
                return [j for j in jobs if isinstance(j, dict)]
            if isinstance(jobs, dict):
                return [{"id": k, **v} for k, v in jobs.items() if isinstance(v, dict)]
        return []

    def list_reminders(self) -> list[dict[str, Any]]:
        out: list[dict[str, Any]] = []
        for job in self._read_cron_jobs():
            jid = str(job.get("id") or job.get("job_id") or job.get("name") or "")
            if not jid:
                continue
            enabled = job.get("enabled", True) and not job.get("paused", False)
            out.append({
                "id": jid,
                "text": str(job.get("prompt") or job.get("name") or jid),
                "name": str(job.get("name") or jid),
                "kind": "routine" if job.get("schedule") else "remind",
                "at": str(job.get("next_run") or job.get("next_run_at") or ""),
                "repeat": str(job.get("schedule") or job.get("cron") or ""),
                "status": "active" if enabled else "paused",
                "thread": "main",
                "last_run": str(job.get("last_run") or job.get("last_run_at") or ""),
                "last_status": str(job.get("last_status") or ""),
                "source": "hermes-cron",
            })
        return out

    def create_reminder(
        self,
        *,
        text: str,
        at: str = "",
        repeat: str = "",
        kind: str = "remind",
        name: str = "",
    ) -> dict[str, Any]:
        schedule = repeat.strip() or at.strip() or "0 9 * * *"
        job_name = name.strip() or f"muse-{uuid.uuid4().hex[:6]}"
        rc, out = self._run_cli("cron", "create", schedule, text, "--name", job_name)
        if rc != 0:
            logger.warning("hermes cron create returned rc={}: {}", rc, out)
        return {
            "id": job_name,
            "name": job_name,
            "text": text,
            "kind": kind,
            "at": at,
            "repeat": schedule,
            "status": "active" if rc == 0 else "error",
            "thread": "main",
            "detail": out,
        }

    def cancel_reminder(self, reminder_id: str) -> bool:
        rc, _ = self._run_cli("cron", "remove", reminder_id)
        return rc == 0

    def fire_reminder(self, reminder_id: str) -> dict[str, Any]:
        rc, out = self._run_cli("cron", "run", reminder_id)
        return {"id": reminder_id, "ok": rc == 0, "output": out}

    def tick(self) -> dict[str, Any]:
        rc, out = self._run_cli("cron", "tick", timeout=30.0)
        return {"ok": rc == 0, "output": out}

    def upcoming(self) -> dict[str, Any]:
        reminders = self.list_reminders()
        active = [r for r in reminders if r.get("status") == "active"]
        next_times = sorted(r["at"] for r in active if r.get("at"))
        return {
            "next_pass": next_times[0] if next_times else None,
            "goals": self.list_goals(limit=50),
            "reminders": active,
            "source": "hermes-cron",
        }

    # ------------------------------------------------------------------ Triggers <-> Hooks
    def triggers_view(self) -> dict[str, Any]:
        triggers: list[dict[str, Any]] = []
        if self.hooks_dir.is_dir():
            for entry in sorted(self.hooks_dir.iterdir()):
                if entry.name.startswith("."):
                    continue
                triggers.append({
                    "id": entry.name,
                    "kind": "hook",
                    "text": entry.name,
                    "match": str(entry),
                    "status": "active",
                    "thread": "main",
                    "source": "hermes-hooks",
                })
        return {"triggers": triggers, "source": "hermes-hooks"}
