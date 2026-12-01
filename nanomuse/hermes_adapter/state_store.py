"""Read-only bridge to Hermes Agent's ``~/.hermes/state.db`` (sessions & messages)."""

from __future__ import annotations

import json
import re
import sqlite3
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from nanomuse.logger import logger
from nanomuse.server.events import now_iso

_EXCLUDED_SOURCES = ("tool", "kanban")

_CHANNEL_ALIASES: dict[str, str] = {
    "side": "side_chats",
    "side_chat": "side_chats",
    "side_chats": "side_chats",
    "web": "side_chats",
    "tui": "side_chats",
    "hermes": "side_chats",
    "app": "side_chats",
    "nanomuse": "side_chats",
    "direct": "side_chats",
    "chat": "side_chats",
    "local": "side_chats",
    "telegram": "telegram",
    "tg": "telegram",
    "cron": "cron",
    "cronjob": "cron",
    "cron_job": "cron",
    "schedule": "cron",
    "scheduled": "cron",
    "discord": "discord",
    "whatsapp": "whatsapp",
    "wa": "whatsapp",
    "cli": "cli",
    "terminal": "cli",
    "shell": "cli",
    "slack": "slack",
    "signal": "signal",
    "email": "email",
    "mail": "email",
    "matrix": "matrix",
    "system": "system",
}

_GENERIC_SOURCES = {"", "hermes", "unknown", "default", "web", "tui", "app", "nanomuse", "direct", "chat", "local"}
_BRACKET_PREFIX_RE = re.compile(r"^\s*\[([a-zA-Z0-9_-]+)\]")
_COLON_PREFIX_RE = re.compile(r"^\s*([a-zA-Z0-9_-]+)\s*[:·]")


def _normalize_token(raw: str) -> str:
    return re.sub(r"[^a-z0-9_-]+", "_", raw.strip().lower()).strip("_")


def detect_session_channel(
    source: str | None,
    title: str | None = "",
    session_id: str | None = "",
) -> str:
    """Resolve a canonical channel key from Hermes session metadata with prefix/format fallbacks."""
    src_norm = _normalize_token(source or "")
    title_str = (title or "").strip()
    title_lower = title_str.lower()
    sid_lower = (session_id or "").strip().lower()

    if title_lower in {"system", "[system]"} or sid_lower in {"system", "h_system"}:
        return "system"

    # Explicit non-generic source takes priority
    if src_norm and src_norm not in _GENERIC_SOURCES:
        return _CHANNEL_ALIASES.get(src_norm, src_norm)

    # Fallback 1: bracket prefix in title, e.g. "[cron] Morning Brief", "[telegram] Alice"
    m_bracket = _BRACKET_PREFIX_RE.match(title_str)
    if m_bracket:
        tok = _normalize_token(m_bracket.group(1))
        if tok in _CHANNEL_ALIASES:
            return _CHANNEL_ALIASES[tok]
        if tok:
            return tok

    # Fallback 2: colon/dot prefix in title, e.g. "telegram · 1234", "cron: daily"
    m_colon = _COLON_PREFIX_RE.match(title_str)
    if m_colon:
        tok = _normalize_token(m_colon.group(1))
        if tok in _CHANNEL_ALIASES and _CHANNEL_ALIASES[tok] != "side_chats":
            return _CHANNEL_ALIASES[tok]

    # Fallback 3: session_id or title prefix heuristics
    for prefix, chan in (
        ("cron", "cron"),
        ("telegram", "telegram"),
        ("tg_", "telegram"),
        ("tg:", "telegram"),
        ("discord", "discord"),
        ("whatsapp", "whatsapp"),
        ("wa_", "whatsapp"),
        ("wa:", "whatsapp"),
        ("cli_", "cli"),
        ("cli:", "cli"),
        ("slack", "slack"),
        ("signal", "signal"),
        ("matrix", "matrix"),
    ):
        if sid_lower.startswith(prefix) or sid_lower.startswith(f"h_{prefix}"):
            return chan
        if title_lower.startswith(prefix) and (
            len(title_lower) == len(prefix)
            or title_lower[len(prefix)] in {" ", ":", "-", "_", "/", "·"}
        ):
            return chan

    if src_norm:
        return _CHANNEL_ALIASES.get(src_norm, src_norm)
    return "side_chats"


def _ts_iso(val: Any) -> str:
    if isinstance(val, (int, float)) and val > 0:
        return datetime.fromtimestamp(val, tz=UTC).isoformat(timespec="milliseconds")
    if isinstance(val, str) and val.strip():
        return val.strip()
    return now_iso()


def _parse_content(raw: Any) -> str:
    if raw is None:
        return ""
    if isinstance(raw, str):
        s = raw.strip()
        if s.startswith("[") and s.endswith("]"):
            try:
                parts = json.loads(s)
                if isinstance(parts, list):
                    texts = [
                        str(p.get("text") or "")
                        for p in parts
                        if isinstance(p, dict) and p.get("type") == "text"
                    ]
                    joined = "\n".join(t for t in texts if t)
                    if joined:
                        return joined
            except json.JSONDecodeError:
                pass
        return raw
    return str(raw)


class HermesStateStore:
    """Reads real Hermes conversations and messages from ``~/.hermes/state.db``."""

    def __init__(self, hermes_home: Path):
        self.db_path = hermes_home / "state.db"

    def _connect(self) -> sqlite3.Connection | None:
        try:
            if not self.db_path.is_file():
                return None
        except OSError:
            return None
        con = sqlite3.connect(f"file:{self.db_path}?mode=ro", uri=True, timeout=5.0)
        con.row_factory = sqlite3.Row
        return con

    def list_sessions(self, limit: int = 50) -> list[dict[str, Any]]:
        con = self._connect()
        if con is None:
            return []
        try:
            rows = con.execute(
                """
                SELECT id, source, title, display_name, started_at, ended_at,
                       last_activity_at, message_count, model, archived
                FROM sessions
                WHERE COALESCE(archived, 0) = 0
                  AND COALESCE(source, '') NOT IN ('tool', 'kanban')
                  AND COALESCE(message_count, 0) > 0
                ORDER BY COALESCE(last_activity_at, ended_at, started_at, 0) DESC
                LIMIT ?
                """,
                (limit,),
            ).fetchall()
            out: list[dict[str, Any]] = []
            for r in rows:
                sid = str(r["id"])
                raw_source = str(r["source"] or "").strip()
                title = str(r["title"] or r["display_name"] or "").strip()
                channel = detect_session_channel(raw_source, title=title, session_id=sid)
                source = raw_source or ("hermes" if channel == "side_chats" else channel)
                if not title:
                    title = f"{source} · {sid[:12]}"
                created = _ts_iso(r["started_at"])
                updated = _ts_iso(r["last_activity_at"] or r["ended_at"] or r["started_at"])
                out.append({
                    "id": sid,
                    "source": source,
                    "channel": channel,
                    "title": title,
                    "created_at": created,
                    "updated_at": updated,
                    "message_count": int(r["message_count"] or 0),
                    "model": str(r["model"] or ""),
                })
            return out
        except Exception as exc:
            logger.debug("Reading Hermes state.db sessions failed: {}", exc)
            return []
        finally:
            con.close()

    def load_events(self, session_id: str, thread_id: str, limit: int = 300) -> list[dict[str, Any]]:
        con = self._connect()
        if con is None:
            return []
        try:
            rows = con.execute(
                """
                SELECT id, role, content, tool_call_id, tool_calls, tool_name,
                       timestamp, reasoning, reasoning_content
                FROM messages
                WHERE session_id = ?
                ORDER BY id DESC
                LIMIT ?
                """,
                (session_id, limit),
            ).fetchall()
            rows.reverse()
            events: list[dict[str, Any]] = []
            tool_by_call_id: dict[str, dict[str, Any]] = {}
            for r in rows:
                role = str(r["role"] or "").lower()
                ts = _ts_iso(r["timestamp"])
                mid = f"hm_{r['id']}"
                text = _parse_content(r["content"])
                if role == "user":
                    if not text.strip():
                        continue
                    events.append({
                        "id": mid,
                        "type": "user",
                        "thread": thread_id,
                        "text": text,
                        "ts": ts,
                    })
                elif role == "assistant":
                    thinking = str(r["reasoning_content"] or r["reasoning"] or "").strip()
                    if text.strip() or thinking:
                        ev: dict[str, Any] = {
                            "id": mid,
                            "type": "assistant",
                            "thread": thread_id,
                            "text": text,
                            "streaming": False,
                            "ts": ts,
                        }
                        if thinking:
                            ev["reasoning"] = thinking
                        events.append(ev)
                    raw_tc = r["tool_calls"]
                    if raw_tc:
                        try:
                            calls = json.loads(raw_tc) if isinstance(raw_tc, str) else raw_tc
                            if isinstance(calls, list):
                                for idx, tc in enumerate(calls):
                                    if not isinstance(tc, dict):
                                        continue
                                    fn = tc.get("function") if isinstance(tc.get("function"), dict) else {}
                                    tname = str(fn.get("name") or tc.get("name") or "tool")
                                    cid = str(tc.get("id") or f"{mid}_{idx}")
                                    raw_args = fn.get("arguments") if "arguments" in fn else tc.get("arguments")
                                    parsed_args: dict[str, Any] = {}
                                    if isinstance(raw_args, dict):
                                        parsed_args = raw_args
                                    elif isinstance(raw_args, str) and raw_args.strip():
                                        try:
                                            obj = json.loads(raw_args)
                                            parsed_args = obj if isinstance(obj, dict) else {"raw": raw_args}
                                        except json.JSONDecodeError:
                                            parsed_args = {"raw": raw_args}
                                    summary = str(
                                        parsed_args.get("command")
                                        or parsed_args.get("path")
                                        or parsed_args.get("url")
                                        or parsed_args.get("query")
                                        or ""
                                    ).strip()[:80]
                                    tev: dict[str, Any] = {
                                        "id": f"{mid}_tc_{idx}",
                                        "type": "tool",
                                        "thread": thread_id,
                                        "tool": tname,
                                        "call_id": cid,
                                        "args": parsed_args,
                                        "summary": summary,
                                        "status": "ok",
                                        "ts": ts,
                                    }
                                    events.append(tev)
                                    tool_by_call_id[cid] = tev
                        except Exception:
                            pass
                elif role == "tool":
                    tname = str(r["tool_name"] or "tool")
                    cid = str(r["tool_call_id"] or mid)
                    existing_tev = tool_by_call_id.get(cid)
                    if existing_tev is not None:
                        existing_tev["output"] = text[:2000]
                    else:
                        events.append({
                            "id": mid,
                            "type": "tool",
                            "thread": thread_id,
                            "tool": tname,
                            "call_id": cid,
                            "status": "ok",
                            "output": text[:2000],
                            "ts": ts,
                        })
            return events
        except Exception as exc:
            logger.debug("Reading Hermes state.db messages for {} failed: {}", session_id, exc)
            return []
        finally:
            con.close()

    def list_recent_tool_calls(self, limit: int = 100) -> list[dict[str, Any]]:
        """Return recent tool calls across non-archived Hermes sessions, newest first."""
        con = self._connect()
        if con is None:
            return []
        try:
            rows = con.execute(
                """
                SELECT m.id, m.session_id, m.role, m.content, m.tool_call_id,
                       m.tool_calls, m.tool_name, m.timestamp,
                       s.title AS session_title, s.display_name AS session_display_name,
                       s.source AS session_source
                FROM messages m
                LEFT JOIN sessions s ON s.id = m.session_id
                WHERE COALESCE(s.archived, 0) = 0
                  AND COALESCE(s.source, '') NOT IN ('tool', 'kanban')
                  AND (
                    (LOWER(COALESCE(m.role, '')) = 'assistant' AND m.tool_calls IS NOT NULL AND TRIM(m.tool_calls) != '')
                    OR LOWER(COALESCE(m.role, '')) = 'tool'
                  )
                ORDER BY m.id DESC
                LIMIT ?
                """,
                (max(limit * 3, 150),),
            ).fetchall()

            outputs_by_call_id: dict[str, str] = {}
            for r in rows:
                if str(r["role"] or "").lower() == "tool":
                    cid = str(r["tool_call_id"] or "").strip()
                    if cid and cid not in outputs_by_call_id:
                        outputs_by_call_id[cid] = _parse_content(r["content"])[:500]

            items: list[dict[str, Any]] = []
            seen_call_ids: set[str] = set()

            # Pass 1: rich tool calls from assistant messages (with paired outputs)
            for r in rows:
                if str(r["role"] or "").lower() != "assistant" or not r["tool_calls"]:
                    continue
                ts = _ts_iso(r["timestamp"])
                sid = str(r["session_id"] or "")
                stitle = str(r["session_title"] or r["session_display_name"] or "").strip()
                mid = f"hm_{r['id']}"
                try:
                    raw_tc = r["tool_calls"]
                    calls = json.loads(raw_tc) if isinstance(raw_tc, str) else raw_tc
                    if not isinstance(calls, list):
                        continue
                    for idx, tc in enumerate(reversed(calls)):
                        if not isinstance(tc, dict):
                            continue
                        orig_idx = len(calls) - 1 - idx
                        fn = tc.get("function") if isinstance(tc.get("function"), dict) else {}
                        tname = str(fn.get("name") or tc.get("name") or "tool")
                        cid = str(tc.get("id") or f"{mid}_{orig_idx}")
                        if cid in seen_call_ids:
                            continue
                        seen_call_ids.add(cid)

                        raw_args = fn.get("arguments") if "arguments" in fn else tc.get("arguments")
                        parsed_args: dict[str, Any] = {}
                        if isinstance(raw_args, dict):
                            parsed_args = raw_args
                        elif isinstance(raw_args, str) and raw_args.strip():
                            try:
                                obj = json.loads(raw_args)
                                parsed_args = obj if isinstance(obj, dict) else {"raw": raw_args}
                            except json.JSONDecodeError:
                                parsed_args = {"raw": raw_args}

                        arg_summary = str(
                            parsed_args.get("command")
                            or parsed_args.get("path")
                            or parsed_args.get("url")
                            or parsed_args.get("query")
                            or parsed_args.get("prompt")
                            or ""
                        ).strip()
                        output = outputs_by_call_id.get(cid, "")
                        title = arg_summary[:120] if arg_summary else tname
                        summary = (output.splitlines()[0].strip() if output.strip() else arg_summary)[:240]
                        items.append({
                            "id": f"{mid}_tc_{orig_idx}",
                            "call_id": cid,
                            "ts": ts,
                            "session_id": sid,
                            "session_title": stitle,
                            "tool": tname,
                            "title": title,
                            "summary": summary,
                            "output": output,
                            "status": "ok",
                        })
                except Exception:
                    continue

            # Pass 2: standalone tool result rows without a matching assistant call
            for r in rows:
                if str(r["role"] or "").lower() != "tool":
                    continue
                mid = f"hm_{r['id']}"
                cid = str(r["tool_call_id"] or mid)
                if cid in seen_call_ids:
                    continue
                seen_call_ids.add(cid)
                ts = _ts_iso(r["timestamp"])
                sid = str(r["session_id"] or "")
                stitle = str(r["session_title"] or r["session_display_name"] or "").strip()
                tname = str(r["tool_name"] or "tool")
                output = _parse_content(r["content"])[:500]
                first_line = output.splitlines()[0].strip() if output.strip() else ""
                items.append({
                    "id": mid,
                    "call_id": cid,
                    "ts": ts,
                    "session_id": sid,
                    "session_title": stitle,
                    "tool": tname,
                    "title": tname,
                    "summary": first_line[:240],
                    "output": output,
                    "status": "ok",
                })

            items.sort(key=lambda x: str(x.get("ts") or ""), reverse=True)
            return items[:limit]
        except Exception as exc:
            logger.debug("Reading Hermes state.db recent tool calls failed: {}", exc)
            return []
        finally:
            con.close()

    def list_recent_activity_turns(self, limit: int = 60) -> list[dict[str, Any]]:
        """Group tool calls per user-prompt / assistant-answer turn across recent sessions."""
        sessions = self.list_sessions(limit=25)
        if not sessions:
            return []
        turns: list[dict[str, Any]] = []
        for sess in sessions:
            sid = sess["id"]
            stitle = sess["title"]
            events = self.load_events(sid, sid, limit=200)
            cur_user: dict[str, Any] | None = None
            cur_tools: list[dict[str, Any]] = []
            cur_replies: list[str] = []
            cur_ts = ""

            def flush_turn() -> None:
                if cur_user is None:
                    return
                if not cur_tools and not cur_replies:
                    return
                raw_prompt = str(cur_user.get("text") or "").strip()
                first_prompt_line = raw_prompt.splitlines()[0].strip() if raw_prompt else stitle
                reply_text = "\n\n".join(r.strip() for r in cur_replies if r.strip())
                first_reply_line = reply_text.splitlines()[0].strip() if reply_text else ""
                has_browser = any(
                    "browser" in str(t.get("tool") or "").lower() or "web" in str(t.get("tool") or "").lower()
                    for t in cur_tools
                )
                has_terminal = any(
                    "terminal" in str(t.get("tool") or "").lower() or "shell" in str(t.get("tool") or "").lower()
                    for t in cur_tools
                )
                category = "browser" if has_browser else ("terminal" if has_terminal else "general")
                steps = [
                    {
                        "id": str(t.get("id") or ""),
                        "call_id": str(t.get("call_id") or ""),
                        "ts": str(t.get("ts") or cur_ts),
                        "thread_id": sid,
                        "session_title": stitle,
                        "tool": str(t.get("tool") or "tool"),
                        "title": str(t.get("summary") or t.get("tool") or "tool")[:120],
                        "summary": (
                            str(t.get("output") or "").splitlines()[0].strip()
                            if str(t.get("output") or "").strip()
                            else str(t.get("summary") or "")
                        )[:240],
                        "args": t.get("args") if isinstance(t.get("args"), dict) else {},
                        "output": str(t.get("output") or "")[:2000],
                        "status": str(t.get("status") or "ok"),
                    }
                    for t in cur_tools
                ]
                subtitle = first_reply_line[:160] if first_reply_line else (
                    f"{len(steps)} tool calls" if steps else ""
                )
                turns.append({
                    "id": f"turn_{cur_user.get('id', sid)}",
                    "ts": cur_ts or str(cur_user.get("ts") or ""),
                    "session_id": sid,
                    "session_title": stitle,
                    "title": first_prompt_line[:120],
                    "subtitle": subtitle,
                    "reply": reply_text[:800],
                    "status": "completed",
                    "category": category,
                    "steps": steps,
                })

            for ev in events:
                etype = ev.get("type")
                if etype == "user":
                    flush_turn()
                    cur_user = ev
                    cur_tools = []
                    cur_replies = []
                    cur_ts = str(ev.get("ts") or "")
                elif cur_user is not None:
                    cur_ts = str(ev.get("ts") or cur_ts)
                    if etype == "tool":
                        cur_tools.append(ev)
                    elif etype == "assistant":
                        txt = str(ev.get("text") or "").strip()
                        if txt:
                            cur_replies.append(txt)
            flush_turn()

        turns.sort(key=lambda x: str(x.get("ts") or ""), reverse=True)
        return turns[:limit]
