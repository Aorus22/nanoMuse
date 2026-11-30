# Plan: nanoMuse UI dengan Engine Hermes Agent

Dokumen ini merancang migrasi arsitektur fork `nanoMuse` (branch `my-fork`) agar menggunakan **Hermes Agent v0.20.0** di host sebagai satu-satunya engine, sambil mempertahankan tampilan dan interaksi **UI nanoMuse** (`web/src/`).

## 1. Keputusan Desain Utama

1. **Koneksi Host Langsung**: Backend adapter `nanoMuse` terhubung langsung ke instance Hermes yang sudah aktif di host (`hermes dashboard` / `tui_gateway` di port `9119`, `hermes-gateway.service`, serta direktori state `~/.hermes`). Dengan begitu, chat dari UI nanoMuse berbagi otak, session, memory, skills, cron, dan channel yang sama dengan CLI dan Telegram/WhatsApp Hermes.
2. **UI Persis nanoMuse, Hermes yang Disesuaikan**: Frontend React (`web/src/`) tetap mempertahankan komponen, layout, dan kontrak API `/api/*` + `WS /ws` milik nanoMuse. Semua translasi model data dilakukan di layer adapter backend Python.
3. **Sembunyikan Fitur Non-Hermes**: Fitur khusus nanoMuse yang tidak relevan dengan Hermes (`Cloud/Sync`, `Account`, `Devices`/Android hands, `Contacts`, `Calendar feeds`, `Avatar Studio`) disembunyikan lewat feature flag `engine: "hermes"` dari `/api/state`. Avatar preset dan animasi mood (`idle`, `working`, `waiting`, `error`) tetap dipertahankan.
4. **Live Browser Sidebar (`my-fork`) Wajib di Fase Awal**: Komponen `LiveVnc.tsx` dan docked `MuseSheet.tsx` tetap menjadi fitur utama sejak Phase 1 dengan mengarahkan browser tool Hermes ke display KasmVNC (`:1`) yang sama.

## 2. Arsitektur Target

```text
Browser (nanoMuse Web UI - web/src/)
   │  REST /api/* + WS /ws + /vnc + /websockify
   ▼
nanoMuse Server Adapter (FastAPI - nanomuse/server/ + nanomuse/hermes_adapter/)
   ├── JSON-RPC WS Client ──► Host Hermes tui_gateway (ws://127.0.0.1:9119/api/ws)
   ├── State & CLI Bridge ──► ~/.hermes/ (config.yaml, memories/, skills/, kanban.db, cron/, gateway)
   └── VNC Reverse Proxy  ──► KasmVNC display :1 (dipakai browser tool Hermes)
```

### Perubahan Deployment
- **Service yang dinonaktifkan**: `nanomuse-daemon-1` (digantikan cron scheduler `hermes-gateway.service`), `nanomuse-muse-1` (digantikan CLI `hermes`), dan `cloud-relay-1` (Cloud/Sync disembunyikan).
- **Konektivitas Container → Host**: `nanomuse-app-1` dijalankan dengan akses ke loopback host (`network_mode: host` atau `extra_hosts: host.docker.internal:host-gateway` dengan bind yang sesuai), mount read/write ke `~/.hermes` (atau akses via `hermes` CLI/WS), dan tetap menjalankan/mem-proxy KasmVNC untuk Live Browser Sidebar.
- **Konfigurasi baru (`.env` / `config.toml`)**:
  - `NANOMUSE_ENGINE=hermes`
  - `HERMES_WS_URL=ws://127.0.0.1:9119/api/ws`
  - `HERMES_HOME=~/.hermes`
  - `HERMES_PROFILE=default` (opsional)
  - `VNC_UPSTREAM=http://127.0.0.1:6901` (atau port KasmVNC aktif)

## 3. Peta Modul Adapter (`nanomuse/hermes_adapter/`)

Membuat paket baru `nanomuse/hermes_adapter/` yang mengimplementasikan interface setara `MuseService` sehingga `nanomuse/server/api.py` cukup memilih backend berdasarkan `NANOMUSE_ENGINE`.

| Modul | Tanggung Jawab | Sumber / Target di Hermes |
| :--- | :--- | :--- |
| `client.py` | Koneksi WebSocket JSON-RPC persisten ke `tui_gateway` (`/api/ws`), handshake `gateway.ready`, auto-reconnect, request-id correlation, dan event fan-out. | `/usr/local/lib/hermes-agent/tui_gateway/ws.py` |
| `sessions.py` | Mapping `Thread` nanoMuse ↔ session Hermes, kirim prompt, stop/interrupt turn, dan translasi event stream (text delta, thinking, tool call/result, notice) ke `TimelineEvent` nanoMuse + update status mood avatar. | `methods_session.py`, `methods_prompt.py`, `hermes_state.py` |
| `approvals.py` | Menangkap event approval / clarify / sudo dari Hermes WS, menerbitkannya sebagai approval card di timeline nanoMuse, dan mengirim balik keputusan dari `POST /api/approvals/{id}`. | `tui_gateway` approval/clarify flow, `hermes approvals` |
| `browser_vnc.py` | Memastikan browser tool Hermes (`browser_provider` / Chrome CDP) memakai display `:1` KasmVNC, memicu event `browser` di timeline saat agent membuka browser agar `MuseSheet` otomatis terbuka di sidebar kanan, dan mempertahankan proxy `/vnc` & `/websockify`. | `LiveVnc.tsx`, `MuseSheet.tsx`, KasmVNC `:1`, Hermes `browser_provider` |
| `goals_cron.py` | Mapping `GoalsScreen` (`/api/goals/*`), `Reminders` (`/api/reminders`), `Triggers` (`/api/triggers`), dan `Upcoming` (`/api/upcoming`) ke `hermes kanban` (`kanban.db`) dan `hermes cron` (`list/create/edit/pause/resume/run/remove/runs/notepad`). | `~/.hermes/kanban.db`, `hermes cron`, `hermes hooks` |
| `feed.py` | Mapping `FeedScreen` (`/api/feed`, `/api/activity`) dari riwayat eksekusi `hermes cron runs`, log gateway, dan riwayat approval. | `hermes cron runs`, `~/.hermes/logs/` |
| `memory.py` | Mapping `MemoryScreen` (`/api/memory/*`) ke file memory terkurasi Hermes (`MEMORY.md`, `USER.md`) dan `hermes memory`, termasuk create/edit/delete per-baris atau per-section. | `~/.hermes/memories/` |
| `skills.py` | Mapping `SkillsScreen` (`/api/skills/*`) ke direktori skill Hermes (list, baca `SKILL.md`, edit, enable/disable, import). | `~/.hermes/skills/`, `hermes skills` |
| `channels.py` | Mapping `ChannelsScreen` (`/api/channels/*`) ke status `hermes-gateway.service`, `channel_directory.json`, dan alur pairing Telegram/WhatsApp/Discord/Slack. | `~/.hermes/channel_directory.json`, `~/.hermes/pairing/`, `hermes gateway` |
| `connections.py` | Mapping `ConnectionsScreen` (`/api/connections/*`, `/api/vault`) ke konfigurasi model, fallback, MCP servers, dan secrets Hermes (hanya menampilkan nama secret, tidak pernah nilai mentahnya). | `~/.hermes/config.yaml`, `hermes model`, `hermes mcp`, `hermes secrets` |

## 4. Mapping Detail Fitur

### A. Chat, Threads & Streaming
- `GET /api/threads` → daftar session Hermes (session utama dipetakan ke `main`, session lain menjadi side chats; session yang berasal dari Telegram/WA juga bisa ditampilkan dengan badge channel asal).
- `POST /api/threads` → buat session baru di Hermes.
- `GET /api/threads/{id}/events` → konversi riwayat pesan & tool call session Hermes ke list `TimelineEvent` nanoMuse.
- `POST /api/threads/{id}/send` → kirim prompt ke `tui_gateway` via JSON-RPC WS; stream token/thinking/tool-call di-broadcast ke `WS /ws` nanoMuse.
- **Mood Avatar**: `turn.start` → `working`, `approval.request` / `clarify.request` → `waiting`, `turn.error` → `error`, `turn.end` → `idle`.

### B. Goals, Reminders & Triggers (UI Tetap nanoMuse)
- **Reminders (`/api/reminders`)** → 1:1 ke `hermes cron` job (jadwal satu kali atau berulang, pause/resume, run now).
- **Goals (`/api/goals`)** → dipetakan ke board/card `hermes kanban` (`kanban.db`), dengan optional `check_in` yang otomatis membuat/mengikat job di `hermes cron` sehingga jadwal check-in tetap berjalan di scheduler Hermes.
- **Upcoming (`/api/upcoming`)** → membaca `next_run` dari semua job `hermes cron` aktif.
- **Triggers (`/api/triggers`)** → dipetakan ke `hermes hooks` / `webhook` untuk event-driven trigger.
- **Manual Tick (`POST /api/tick`)** → memanggil `hermes cron tick` atau `hermes cron run <job_id>`.

### C. Pemangkasan UI (`web/src/`)
Saat `/api/state` mengembalikan `engine: "hermes"` (dan/atau `features` flags):
- **Sidebar (`web/src/components/Sidebar.tsx`)**: sembunyikan tab `Devices`, `Account`, dan `Ideas` (atau opsional arahkan `Ideas` ke `cron/suggestions` Hermes). Tab aktif: `Chat`, `Feed`, `Goals`, `Library`, `Settings` (+ `Coding` jika mode developer aktif).
- **Settings (`web/src/screens/SettingsScreen.tsx`)**: sembunyikan menu `Cloud / Sync`, `Contacts`, `Calendar`, `Avatar Studio`, dan `Phone / Hands`. Pertahankan `Profile` (nama & avatar preset), `Memory`, `Skills`, `Channels`, `Connections` (Model & MCP), `Approvals/Security`, dan `Theme/Language`.
- **SignInGate / Onboarding**: lewati flow login `nanoMuse Cloud`; cukup gunakan token auth lokal seperti sekarang.

## 5. Roadmap Implementasi Bertahap

### Phase 1 — Pondasi Adapter, Chat Real-time & Live VNC Browser Sidebar (MVP)
- [ ] Inspeksi protokol JSON-RPC `tui_gateway` (`methods_session.py`, `methods_prompt.py`, auth token/handshake port `9119`).
- [ ] Bangun `nanomuse/hermes_adapter/client.py` (WS client + reconnect) dan `sessions.py` (list threads, load history, send prompt, streaming delta/thinking/tool-call, stop/interrupt).
- [ ] Tambahkan switch `NANOMUSE_ENGINE=hermes` di `nanomuse/server/api.py` dan `nanomuse/app.py`.
- [ ] Integrasikan **Live VNC Browser Sidebar**: pastikan browser tool Hermes berjalan di display KasmVNC `:1` (atau CDP terhubung ke Chrome di display `:1`), proxy `/vnc` & `/websockify` tetap berfungsi, dan event tool browser Hermes memicu buka-tutup `MuseSheet` + `LiveVnc.tsx`.
- [ ] Update `docker-compose.yml` untuk koneksi ke host Hermes dan matikan `nanomuse-daemon` / `nanomuse-muse` yang sudah tidak dipakai.

### Phase 2 — Approvals, Mood Avatar & Penyembunyian Tab Non-Hermes
- [ ] Implementasi `approvals.py`: hubungkan event approval & clarify dari `tui_gateway` ke approval card di `ChatScreen` dan `POST /api/approvals/{id}`.
- [ ] Hubungkan siklus turn Hermes ke status avatar (`idle`, `working`, `waiting`, `error`).
- [ ] Tambahkan flag `engine` & `features` di `/api/state`, lalu sembunyikan `Account/Cloud`, `Sync`, `Devices`, `Contacts`, `Calendar`, dan `Avatar Studio` di `web/src/` (`Sidebar.tsx`, `SettingsScreen.tsx`, `App.tsx`).

### Phase 3 — Goals, Reminders, Triggers & Feed ↔ Hermes Cron & Kanban
- [ ] Implementasi `goals_cron.py`: CRUD `Reminders` ↔ `hermes cron`, `Goals` ↔ `hermes kanban` (+ sinkronisasi `check_in` ke `hermes cron`), `Upcoming` ↔ jadwal cron berikutnya, `POST /api/tick` ↔ `hermes cron tick`.
- [ ] Implementasi `feed.py`: tampilkan riwayat `hermes cron runs` dan aktivitas background Hermes di `FeedScreen` & `/api/activity`.

### Phase 4 — Memory, Skills & Workspace Files
- [ ] Implementasi `memory.py`: baca, tambah, edit, dan hapus entri di `~/.hermes/memories/` (`MEMORY.md`, `USER.md`) lewat `MemoryScreen`.
- [ ] Implementasi `skills.py`: list, preview, edit, enable/disable skill dari `~/.hermes/skills/` lewat `SkillsScreen`.
- [ ] Pastikan `LibraryScreen` (`/api/files/*`) mengarah ke workspace yang diakses Hermes sehingga file hasil kerja agent langsung bisa dibuka/diunduh dari UI nanoMuse.

### Phase 5 — Channels, Connections & Hardening
- [ ] Implementasi `channels.py`: tampilkan status & pairing `hermes-gateway.service` (Telegram, WhatsApp, Discord, Slack) di `ChannelsScreen`.
- [ ] Implementasi `connections.py`: baca & ubah model/fallback, MCP servers, dan daftar nama secrets Hermes lewat `ConnectionsScreen` & `/api/vault`.
- [ ] Tambahkan unit/integration test untuk adapter di `tests/test_hermes_adapter.py`, verifikasi reconnect saat `hermes dashboard` restart, dan rapikan `docker-compose.yml` (hapus duplikasi bind mount).

## 6. Risiko Teknis & Mitigasi

- **Autentikasi `hermes dashboard` (port `9119`)**: Jika server `tui_gateway` memerlukan token/session auth, baca konfigurasi auth dari `~/.hermes` atau jalankan endpoint loopback terautentikasi lewat `HERMES_AUTH_TOKEN` di `.env`.
- **Konflik akses SQLite (`kanban.db` / `state.db`)**: Gunakan mode WAL & read-only untuk pembacaan langsung, atau delegasikan semua operasi tulis (write) melalui JSON-RPC WS / CLI `hermes` agar tidak terjadi database lock dengan `hermes-gateway.service`.
- **Browser Hermes vs KasmVNC `:1`**: Pastikan `DISPLAY=:1` atau endpoint CDP Chrome KasmVNC dikonfigurasi di `browser_provider` Hermes supaya aksi browser dari Hermes tampil real-time di `LiveVnc.tsx`.
- **Sinkronisasi session lintas channel**: Karena satu otak Hermes melayani Telegram/WA dan Web UI sekaligus, adapter perlu menangani event masuk yang dipicu dari luar Web UI agar timeline tetap konsisten saat halaman dibuka.

## 7. Checklist Verifikasi

- [ ] Chat di Web UI nanoMuse mengalir real-time dari Hermes (teks, thinking, tool call) dan session-nya terbaca di `hermes sessions`.
- [ ] Saat Hermes memakai browser tool, `LiveVnc.tsx` di sidebar kanan menampilkan sesi browser aktif dan menerima klik/ketikan user.
- [ ] Approval card muncul di UI nanoMuse saat Hermes meminta izin aksi berbahaya dan eksekusi berlanjut/batal sesuai klik user.
- [ ] Membuat reminder/goal di UI nanoMuse muncul di `hermes cron list` / `hermes kanban`, dan hasil run cron tampil di tab `Feed`.
- [ ] Edit memory & skill di UI nanoMuse langsung mengubah file di `~/.hermes/memories/` dan `~/.hermes/skills/`.
- [ ] Tab `Cloud/Sync`, `Devices`, `Contacts`, `Calendar`, dan `Avatar Studio` tidak lagi tampil di UI.
- [ ] `cd web && npm run build` dan `python -m pytest -q` lulus tanpa error.
