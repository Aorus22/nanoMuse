# Design v2 — TRUE live view via voxl (H.264/WebCodecs)

## What we have now (verified)
- Chrome runs **on X display :1** (the KDE/Xfce desktop KasmVNC already streams),
  CDP 9222 (host) / 9223 (socat bridge for the container). nanoMuse browser tool
  connects via `connect_over_cdp` — the agent drives the **visible** Chrome.
- voxl (`/home/aorus/voxl-test/voxl`) streams the whole X display :1 as H.264 over
  WebSocket with WebCodecs playback, ~60 FPS, with input (XTEST click/scroll/keys),
  login token, `--allowed-hosts`.
- KasmVNC (Xvnc :1) also serves the same display (5901 RFB / 8443 web).

## Plan
1. **Sidebar embeds voxl's client** (the H.264/WebCodecs canvas + input) pointed at
   `wss://muse.nadif.dev/voxl/...` — expose voxl under the SAME hostname via the
   tunnel (ingress `museapp.nadif.dev/voxl*` or a subpath through the runtime).
   Simplest: add a second tunnel hostname `voxl.nadif.dev` (ingress :8445) OR route
   via the runtime as a reverse proxy (keeps single origin, no CORS).
2. **Take over flow**: when the user takes over, the sidebar switches from JPEG
   snapshot mode to the voxl live canvas (true 60fps) and input goes over voxl's
   WebSocket; "Done" hands back exactly as today (hold API unchanged).
3. Agent and user share the SAME page (CDP), so no handoff state to reconcile.

## Why voxl over the CDP screencast
- CDP screencast fights the tool for the page session and re-negotiates per navigation;
  voxl is display-level, independent of the tool, proven here at 60 FPS.
- One H.264 encoder for any number of viewers; WebCodecs is supported in Chrome/Edge
  desktop (the user's browser), graceful JPEG fallback elsewhere.

## Immediate work
- (a) verify voxl streams display :1 right now (it runs; 401 w/o token, 200 with)
- (b) reverse-proxy /voxl through the runtime (auth-gated with the app token) or a
  dedicated hostname; then embed.
"""
