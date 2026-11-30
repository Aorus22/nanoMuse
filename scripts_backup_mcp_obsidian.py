#!/usr/bin/env python3
"""MCP stdio server exposing the aorus Obsidian vault (read/write markdown).

Runs inside the helper container mcp-obsidian-host (vault mounted at /vault).
mcp SDK 2.3.0: handlers passed to Server(on_list_tools=, on_call_tool=) with
(ctx, params) signatures returning types.ListToolsResult / types.CallToolResult.
"""
import os
import re
from pathlib import Path

import anyio
from mcp import types
from mcp.server.lowlevel import Server
from mcp.types import TextContent, Tool

VAULT = Path(os.environ.get("VAULT_DIR", "/vault"))
ALLOW_EXT = {".md", ".txt", ".json", ".canvas"}

server = Server("obsidian-vault")


def _safe(p: Path) -> Path:
    resolved = (VAULT / p).resolve() if not p.is_absolute() else p.resolve()
    if VAULT not in resolved.parents and resolved != VAULT:
        raise ValueError(f"path outside vault: {p}")
    return resolved


TOOLS = [
    Tool(name="vault_search", description="Search notes in the Obsidian vault (regex, case-insensitive).", inputSchema={
        "type": "object", "properties": {
            "pattern": {"type": "string"},
            "limit": {"type": "integer", "default": 20},
        }, "required": ["pattern"]}),
    Tool(name="vault_read", description="Read a note from the vault (path relative to vault root).", inputSchema={
        "type": "object", "properties": {"path": {"type": "string"}}, "required": ["path"]}),
    Tool(name="vault_write", description="Create or overwrite a note in the vault.", inputSchema={
        "type": "object", "properties": {
            "path": {"type": "string"}, "content": {"type": "string"}}, "required": ["path", "content"]}),
    Tool(name="vault_list", description="List notes under a folder of the vault.", inputSchema={
        "type": "object", "properties": {"folder": {"type": "string", "default": ""}}}),
]


async def list_tools(ctx, params) -> types.ListToolsResult:
    return types.ListToolsResult(tools=TOOLS)


async def call_tool(ctx, params) -> types.CallToolResult:
    name = params.name
    args = dict(params.arguments or {})
    try:
        if name == "vault_search":
            pat = re.compile(args["pattern"], re.I)
            limit = int(args.get("limit", 20))
            hits = []
            for p in VAULT.rglob("*"):
                if p.suffix.lower() not in ALLOW_EXT or ".obsidian" in p.parts or ".git" in p.parts:
                    continue
                try:
                    text = p.read_text(encoding="utf-8", errors="replace")
                except OSError:
                    continue
                for i, line in enumerate(text.splitlines(), 1):
                    if pat.search(line):
                        hits.append(f"{p.relative_to(VAULT)}:{i}: {line.strip()[:120]}")
                        if len(hits) >= limit:
                            break
                if len(hits) >= limit:
                    break
            text_out = "\n".join(hits) or "no matches"
        elif name == "vault_read":
            p = _safe(Path(args["path"]))
            text_out = p.read_text(encoding="utf-8", errors="replace")
        elif name == "vault_write":
            p = _safe(Path(args["path"]))
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(args["content"], encoding="utf-8")
            text_out = f"written: {p}"
        elif name == "vault_list":
            folder = VAULT / args.get("folder", "")
            out = []
            for p in sorted(folder.rglob("*")):
                if ".obsidian" in p.parts or ".git" in p.parts:
                    continue
                if p.is_file() and p.suffix.lower() in ALLOW_EXT:
                    out.append(str(p.relative_to(VAULT)))
                if len(out) >= 200:
                    break
            text_out = "\n".join(out)
        else:
            return types.CallToolResult(content=[TextContent(type="text", text=f"unknown tool {name}")], is_error=True)
    except Exception as e:  # noqa: BLE001
        return types.CallToolResult(content=[TextContent(type="text", text=f"error: {e}")], is_error=True)
    return types.CallToolResult(content=[TextContent(type="text", text=text_out)])


async def _main():
    from mcp.server.stdio import stdio_server
    s = Server("obsidian-vault", on_list_tools=list_tools, on_call_tool=call_tool)
    async with stdio_server() as (rd, wr):
        await s.run(rd, wr, s.create_initialization_options())

if __name__ == "__main__":
    anyio.run(_main)
