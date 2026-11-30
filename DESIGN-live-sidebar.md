#!/usr/bin/env python3
"""Design decision for the live browser sidebar (Muse-style take over on the web).

Goal (user request): web console take-over like Meta Muse — a live view docked at
the side, not a modal, and not just per-action screenshots.

Chosen approach: **sidebar panel + server-driven live stream (JPEG parts)**.

Why not CDP screencast (Page.startScreencast):
- needs a second CDP session per viewer over the same Playwright page; Playwright
  allows one CDP session per page at a time in some versions, and it fights with
  the tool's own screenshots; also must be re-established per page/navigation.
- big protocol surface, hard to keep in sync with the tool's actions.

Why JPEG polling stream (chosen):
- the runtime already produces frames via Browser.on_frame -> webui.browser_frames
  (in-memory, per thread, last 12). We add a tiny "live" frame generator on the
  SERVER side: when a stream client is attached, the browser tool takes an extra
  screenshot every ~700 ms while the page is open (only when nobody else holds the
  browser lock), stored as `self.browser_frames[thread]["live"]`.
- the endpoint `/api/browser/{thread}/live.jpg` returns that latest frame with
  no-store; the client `<img>` polls it continuously while the sidebar is open.
  ~1.4 fps, ~15-40 KB/frame = ~100-250 kbit/s worst case. Muse-like enough for
  watching; taps still go through /control (unchanged).
- no WebM/hardware encode needed (host has none), works through the Cloudflare
  tunnel (plain HTTP images), survives proxies better than SSE.

Sidebar layout (like Muse's right panel):
- on wide screens (>= md) the BrowserViewer renders as a right-docked panel
  (fixed right, full height, ~380-460px) with the live view, Take over / Done,
  url bar — the chat stays usable on the left.
- on narrow screens it stays a Sheet (mobile keeps the existing UX).
- the panel opens automatically when a browser event goes live (watch mode) and
  can be closed; Take over / Done flow unchanged (holds API unchanged).

Server changes:
1. webui: `live_frame` slot + `live_viewers` count per thread.
2. browser tool: when `on_frame` is set AND the webui has live viewers for the
   thread, a background task screenshots at LIVE_FPS while open (never while the
   agent holds the lock or a run is mid-action; skipped when the page is closed).
3. api: GET /api/browser/{thread}/live.jpg (no-store) + POST /api/browser/{thread}/live
   {on: true|false} to attach/detach a viewer (so the loop only runs when watched).

Frontend changes:
- BrowserViewer: two render modes (sidebar >=md, Sheet <md); live <img> polling
  /live.jpg every 500ms while open; same controls; auto-open on live browser card.
- ChatScreen: browserView stays (event id), plus a `browserDock` boolean set when
  a live browser event arrives; sidebar shows the latest browser event for the
  active thread.
"""
print(__doc__)
