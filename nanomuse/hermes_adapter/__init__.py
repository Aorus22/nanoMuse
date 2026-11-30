"""Hermes Agent v0.20.0 engine adapter for nanoMuse UI.

Keeps nanoMuse's HTTP + WebSocket API contract intact while delegating agent
execution, sessions, approvals, cron, kanban goals, memory, skills, channels,
and connections directly to the host Hermes Agent runtime.
"""

from __future__ import annotations

from nanomuse.hermes_adapter.client import HermesClient, HermesClientConfig, HermesRPCError
from nanomuse.hermes_adapter.service import HermesMuseService, hermes_engine_enabled

__all__ = [
    "HermesClient",
    "HermesClientConfig",
    "HermesMuseService",
    "HermesRPCError",
    "hermes_engine_enabled",
]
