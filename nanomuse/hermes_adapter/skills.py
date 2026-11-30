"""Bridge between nanoMuse SkillsScreen and ``~/.hermes/skills/``."""

from __future__ import annotations

import re
import shutil
from pathlib import Path
from typing import Any

_FRONTMATTER_RE = re.compile(r"^---\s*\n(.*?)\n---\s*\n?", re.DOTALL)


def _parse_frontmatter(text: str) -> dict[str, str]:
    m = _FRONTMATTER_RE.match(text)
    if not m:
        return {}
    meta: dict[str, str] = {}
    for line in m.group(1).splitlines():
        if ":" in line:
            k, v = line.split(":", 1)
            meta[k.strip().lower()] = v.strip().strip("\"'")
    return meta


def _safe_skill_slug(name: str) -> str:
    slug = re.sub(r"[^a-zA-Z0-9._/-]+", "-", name.strip()).strip("/")
    if not slug or ".." in slug.split("/"):
        raise ValueError(f"invalid skill name: {name!r}")
    return slug


class HermesSkillsBridge:
    """Exposes ``~/.hermes/skills/`` using nanoMuse's Skills API shape."""

    def __init__(self, hermes_home: Path):
        self.skills_dir = hermes_home / "skills"

    def _iter_skill_files(self) -> list[tuple[str, Path]]:
        if not self.skills_dir.is_dir():
            return []
        found: list[tuple[str, Path]] = []
        for skill_md in sorted(self.skills_dir.rglob("SKILL.md")):
            rel_parts = skill_md.relative_to(self.skills_dir).parts
            if any(p.startswith(".") for p in rel_parts):
                continue
            slug = "/".join(rel_parts[:-1])
            if slug:
                found.append((slug, skill_md))
        return found

    def _is_enabled(self, skill_dir: Path) -> bool:
        return not (skill_dir / ".disabled").exists()

    def _to_info(self, slug: str, skill_md: Path) -> dict[str, Any]:
        text = skill_md.read_text("utf-8", errors="replace")
        meta = _parse_frontmatter(text)
        return {
            "name": slug,
            "title": meta.get("name") or slug.split("/")[-1],
            "description": meta.get("description", ""),
            "enabled": self._is_enabled(skill_md.parent),
            "source": "hermes",
            "path": str(skill_md.relative_to(self.skills_dir)),
        }

    def skills_view(self) -> dict[str, Any]:
        skills = [self._to_info(slug, p) for slug, p in self._iter_skill_files()]
        return {"skills": skills, "source": "hermes"}

    def skill_view(self, name: str) -> dict[str, Any] | None:
        slug = _safe_skill_slug(name)
        skill_md = self.skills_dir / slug / "SKILL.md"
        if not skill_md.is_file():
            return None
        info = self._to_info(slug, skill_md)
        info["content"] = skill_md.read_text("utf-8", errors="replace")
        return info

    def save_skill(self, content: str, name: str = "") -> dict[str, Any]:
        meta = _parse_frontmatter(content)
        slug = _safe_skill_slug(name or meta.get("name") or "custom-skill")
        target_dir = self.skills_dir / slug
        target_dir.mkdir(parents=True, exist_ok=True)
        skill_md = target_dir / "SKILL.md"
        tmp = target_dir / "SKILL.md.tmp"
        tmp.write_text(content, "utf-8")
        tmp.replace(skill_md)
        return self.skill_view(slug) or {"name": slug, "content": content, "enabled": True}

    def remove_skill(self, name: str) -> bool:
        slug = _safe_skill_slug(name)
        target_dir = self.skills_dir / slug
        if not target_dir.is_dir():
            return False
        shutil.rmtree(target_dir)
        return True

    def set_skill_enabled(self, name: str, enabled: bool) -> dict[str, Any] | None:
        slug = _safe_skill_slug(name)
        target_dir = self.skills_dir / slug
        skill_md = target_dir / "SKILL.md"
        if not skill_md.is_file():
            return None
        marker = target_dir / ".disabled"
        if enabled:
            marker.unlink(missing_ok=True)
        else:
            marker.write_text("disabled via nanoMuse UI\n", "utf-8")
        return self._to_info(slug, skill_md)
