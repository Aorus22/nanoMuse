"""Bridge between nanoMuse MemoryScreen and Hermes curated Markdown memory files."""

from __future__ import annotations

import hashlib
from pathlib import Path
from typing import Any

from nanomuse.server.events import now_iso

_MEMORY_FILES = (
    ("profile", "USER.md"),
    ("memory", "MEMORY.md"),
)


def _entry_id(category: str, line: str, index: int) -> str:
    digest = hashlib.sha1(f"{category}:{index}:{line}".encode("utf-8")).hexdigest()[:10]
    return f"hm_{category[:3]}_{digest}"


class HermesMemoryBridge:
    """Reads and edits ``~/.hermes/memories/MEMORY.md`` and ``USER.md`` as nanoMuse MemoryItems."""

    def __init__(self, hermes_home: Path):
        self.memories_dir = hermes_home / "memories"

    def _file_for_category(self, category: str) -> Path:
        cat = (category or "memory").strip().lower()
        filename = "USER.md" if cat in {"profile", "user", "identity", "preference"} else "MEMORY.md"
        return self.memories_dir / filename

    def _parse_file(self, category: str, path: Path) -> list[dict[str, Any]]:
        if not path.is_file():
            return []
        items: list[dict[str, Any]] = []
        mtime = path.stat().st_mtime
        ts = now_iso()
        for idx, raw in enumerate(path.read_text("utf-8", errors="replace").splitlines()):
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            content = line[2:].strip() if line.startswith(("- ", "* ")) else line
            if not content:
                continue
            items.append({
                "id": _entry_id(category, content, idx),
                "content": content,
                "category": category,
                "source": path.name,
                "line_index": idx,
                "created_at": ts,
                "updated_at": ts,
                "mtime": mtime,
            })
        return items

    def list_memories(self, query: str = "") -> list[dict[str, Any]]:
        items: list[dict[str, Any]] = []
        for cat, fname in _MEMORY_FILES:
            items.extend(self._parse_file(cat, self.memories_dir / fname))
        q = query.strip().lower()
        if q:
            items = [m for m in items if q in m["content"].lower() or q in m["category"].lower()]
        return items

    def add_memory(self, content: str, category: str = "memory") -> dict[str, Any]:
        text = content.strip()
        if not text:
            raise ValueError("memory content cannot be empty")
        self.memories_dir.mkdir(parents=True, exist_ok=True)
        path = self._file_for_category(category)
        existing = path.read_text("utf-8") if path.is_file() else ""
        prefix = "\n" if existing and not existing.endswith("\n") else ""
        updated = f"{existing}{prefix}- {text}\n"
        tmp = path.with_suffix(".md.tmp")
        tmp.write_text(updated, "utf-8")
        tmp.replace(path)
        items = self._parse_file("profile" if path.name == "USER.md" else "memory", path)
        return items[-1]

    def delete_memory(self, memory_id: str) -> bool:
        for cat, fname in _MEMORY_FILES:
            path = self.memories_dir / fname
            if not path.is_file():
                continue
            lines = path.read_text("utf-8", errors="replace").splitlines()
            parsed = self._parse_file(cat, path)
            match = next((m for m in parsed if m["id"] == memory_id), None)
            if match is None:
                continue
            idx = match["line_index"]
            if 0 <= idx < len(lines):
                del lines[idx]
                tmp = path.with_suffix(".md.tmp")
                tmp.write_text("\n".join(lines) + ("\n" if lines else ""), "utf-8")
                tmp.replace(path)
                return True
        return False
