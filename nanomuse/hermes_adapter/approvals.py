"""Bridge between Hermes ``approval.request`` / ``clarify.request`` and nanoMuse approval cards."""

from __future__ import annotations

import uuid
from dataclasses import dataclass, field
from typing import Any

from nanomuse.hermes_adapter.client import HermesClient
from nanomuse.server.events import now_iso


@dataclass
class PendingHermesApproval:
    approval_id: str
    kind: str  # "approval" | "clarify" | "sudo"
    session_id: str
    thread_id: str
    event_id: str
    tool: str
    summary: str
    request_id: str = ""
    choices: list[str] = field(default_factory=list)
    created_at: str = field(default_factory=now_iso)


def _map_scope_to_hermes_choice(approved: bool, scope: str) -> str:
    if not approved:
        return "deny"
    s = (scope or "once").strip().lower()
    if s in {"always", "permanent", "allow_always"}:
        return "allow_always"
    if s in {"session", "thread", "conversation", "allow_session"}:
        return "allow_session"
    return "allow"


class HermesApprovalBridge:
    """Tracks pending Hermes approval/clarify requests and resolves them via JSON-RPC."""

    def __init__(self, client: HermesClient):
        self._client = client
        self._pending: dict[str, PendingHermesApproval] = {}

    @property
    def pending_count(self) -> int:
        return len(self._pending)

    def pending_views(self) -> list[dict[str, Any]]:
        return [
            {
                "id": p.approval_id,
                "kind": p.kind,
                "thread": p.thread_id,
                "tool": p.tool,
                "summary": p.summary,
                "ts": p.created_at,
                "choices": p.choices,
            }
            for p in self._pending.values()
        ]

    def register_approval(
        self,
        *,
        session_id: str,
        thread_id: str,
        payload: dict[str, Any],
        kind: str = "approval",
    ) -> tuple[PendingHermesApproval, dict[str, Any]]:
        approval_id = f"apr_{uuid.uuid4().hex[:10]}"
        tool = str(payload.get("tool") or payload.get("command_name") or kind)
        summary = str(
            payload.get("command")
            or payload.get("description")
            or payload.get("question")
            or payload.get("prompt")
            or payload.get("reason")
            or "Hermes requests approval"
        )
        req_id = str(payload.get("request_id") or payload.get("id") or "")
        raw_choices = payload.get("choices") or payload.get("options") or []
        choices = [str(c) for c in raw_choices] if isinstance(raw_choices, list) else []

        item = PendingHermesApproval(
            approval_id=approval_id,
            kind=kind,
            session_id=session_id,
            thread_id=thread_id,
            event_id=approval_id,
            tool=tool,
            summary=summary,
            request_id=req_id,
            choices=choices,
        )
        self._pending[approval_id] = item

        if kind == "clarify":
            event = {
                "id": approval_id,
                "type": "question",
                "question_id": approval_id,
                "text": summary,
                "options": choices,
                "status": "pending",
            }
        else:
            event = {
                "id": approval_id,
                "type": "approval",
                "approval_id": approval_id,
                "tool": tool,
                "summary": summary,
                "risk": str(payload.get("risk") or "high"),
                "reason": str(payload.get("reason") or ""),
                "status": "pending",
            }
        return item, event

    def expire_by_request_id(self, request_id: str) -> PendingHermesApproval | None:
        for aid, item in list(self._pending.items()):
            if item.request_id and item.request_id == request_id:
                return self._pending.pop(aid, None)
        return None

    async def decide(
        self,
        approval_id: str,
        *,
        approved: bool,
        scope: str = "once",
        reason: str = "",
    ) -> PendingHermesApproval | None:
        item = self._pending.pop(approval_id, None)
        if item is None:
            return None
        if item.kind == "clarify":
            answer = reason or ("yes" if approved else "no")
            await self._client.call(
                "clarify.respond",
                {
                    "session_id": item.session_id,
                    "request_id": item.request_id,
                    "answer": answer,
                },
            )
        elif item.kind == "sudo":
            await self._client.call(
                "sudo.respond",
                {
                    "session_id": item.session_id,
                    "request_id": item.request_id,
                    "approved": approved,
                    "password": reason,
                },
            )
        else:
            choice = _map_scope_to_hermes_choice(approved, scope)
            await self._client.call(
                "approval.respond",
                {
                    "session_id": item.session_id,
                    "choice": choice,
                    "all": scope in {"always", "all"},
                },
            )
        return item

    async def forget_all(self) -> None:
        for aid in list(self._pending.keys()):
            await self.decide(aid, approved=False, scope="once", reason="cleared")
