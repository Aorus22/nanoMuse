# Plan: Penyelarasan UI Android Hermes dengan Tampilan Asli nanoMuse

Tanggal: 2026-11-30  
Branch target: `my-fork`  
Cakupan utama: `android/src/android/app/src/main/java/io/github/nanomuse/` dan `nanomuse/hermes_adapter/`

---

## 1. Latar Belakang & Gap Saat Ini

Saat mode server Hermes aktif (`directCfg.enabled` di `NanoMuseHome.kt`), aplikasi Android saat ini merender `HermesChatScreen.kt` yang dibuat terpisah dari komponen UI asli nanoMuse. Akibatnya muncul 4 perbedaan UX utama dibanding tampilan Muse asli:

1. **Header tanpa avatar karakter**: `HermesChatScreen.kt` menampilkan header `Row` polos (tombol menu, judul thread, subtitle `hermes · 1.0.9`, dan menu titik tiga), bukan `MuseHeader` (`AgentAvatarDisc` + `MuseNamePill`) yang bisa diklik.
2. **Pesan asisten tanpa bubble chat**: `HermesTimelineEvent.Assistant` dan `HermesStreamingBubble` merender Markdown polos selebar layar (`fillMaxWidth()`), belum dibungkus bubble card membulat seperti di Muse asli.
3. **Tool call tampil inline di chat utama**: setiap `HermesTimelineEvent.Tool` dirender sebagai `ToolCallCard` di dalam `LazyColumn` chat sehingga memenuhi timeline percakapan.
4. **Halaman profil karakter (`AgentProfileScreen`) belum terhubung ke Hermes**: `AgentProfileScreen.kt` masih membaca data lokal perangkat (`SoulStore`, `ChatRepository` Room, `Grants` lokal, `ScheduledTaskStore`), belum punya tab ke-5 (Monitor/Live Browser), dan belum menampilkan riwayat tool call Hermes di Tab 1.

---

## 2. Keputusan Desain (Disepakati)

1. **Header & Avatar Karakter (`MuseHeader`)**:
   - `HermesChatScreen.kt` diganti menggunakan `MuseHeader` (`AgentAvatarDisc` + `MuseNamePill` di tengah atas, `MuseRoundButton` drawer di kiri, dan `MoreMenu`/aksi di kanan).
   - Status singkat (`online`, `On it`, detail langkah aktif, atau jumlah approval pending) tampil pada baris kedua di `MuseNamePill`.
   - Judul side-chat (jika `activeThread != "main"`) ditampilkan sebagai chip kecil di bawah pill.
   - Tap pada avatar atau `MuseNamePill` membuka halaman profil karakter (`AgentProfileScreen`).
2. **Bubble Chat & `Thinking...` Boleh Tampil**:
   - Pesan asisten (`HermesTimelineEvent.Assistant` dan `HermesStreamingBubble`) dibungkus dalam bubble card membulat (`RoundedCornerShape`, warna permukaan gelap/surface sesuai tema Muse) dengan lebar proporsional dan `TimeDivider` antar jeda waktu.
   - Blok `Thinking...` (`ReasoningFold`) **tetap dipertahankan** di dalam bubble asisten (collapsible, default tertutup setelah selesai atau terbuka saat streaming).
   - `HermesTimelineEvent.Tool` **tidak lagi dirender** di timeline chat utama. Event interaktif yang tetap tampil di chat: `User`, `Assistant`, `Approval`, `Question`, `Hold`, `Artifact`, dan `Notice`.
3. **Halaman Profil Karakter 5 Tab (`AgentProfileScreen` Mode Hermes)**:
   - Tampilan atas mengikuti desain Muse asli: tombol tutup (`X`) di kiri, tombol `Share` di kanan, `AgentAvatar` + badge pensil di tengah, nama karakter, dan status (`online` / `working` / `waiting`).
   - Segmented bar di bawah nama memakai **5 tab ikon**:
     1. **Tab 1 — Activity (List)**: riwayat tool call Hermes dikelompokkan per tanggal (`Today`, `Nov 17`, dst.), menampilkan ikon kategori tool, judul aksi, ringkasan 1–2 baris, dan timestamp.
     2. **Tab 2 — Approvals (Shield)**: pending approvals dari Hermes beserta tombol setuju/tolak dan standing permissions/grants.
     3. **Tab 3 — Browser / Live VNC (Monitor)**: status sesi browser Hermes dan akses ke Live VNC (`/vnc` / WebView atau viewer bawaan).
     4. **Tab 4 — Daily / Cron (Clock)**: daftar jadwal `hermes cron` / routines beserta status aktif dan jadwal berikutnya.
     5. **Tab 5 — Soul & Memory (Fingerprint)**: profil karakter dan daftar memory Hermes (`/api/memory`).
4. **Sumber Data Tool Calls di Tab 1 (Pendekatan Hybrid)**:
   - **Lapisan instan (Client-side `HermesServerStore`)**: mengumpulkan seluruh `HermesTimelineEvent.Tool` dari thread yang sudah ter-load serta event tool real-time dari WebSocket `/ws`.
   - **Lapisan riwayat lengkap (Backend `hermes_adapter`)**: menyediakan endpoint agregasi (memperluas `/api/activity` atau menambah `/api/hermes/tool-calls`) yang membaca riwayat tool call lintas sesi dari `~/.hermes/state.db` melalui `state_store.py`, lalu Android menggabungkan dan men-deduplikasi keduanya berdasarkan `id` + timestamp.

---

## 3. Peta Perubahan File

### A. Android (`android/src/android/app/src/main/java/io/github/nanomuse/`)

| File | Rencana Perubahan |
| :--- | :--- |
| `ui/server/HermesChatScreen.kt` | Ganti header `Row` dengan `MuseHeader` + `onAvatarClick` untuk membuka profil; filter `HermesTimelineEvent.Tool` keluar dari `LazyColumn`; bungkus `Assistant` & `HermesStreamingBubble` ke dalam bubble card rounded dengan `ReasoningFold` tetap di dalamnya; tambahkan `TimeDivider` antar jeda pesan; rapikan composer bawah (`+`, `Message`, tombol kirim/stop). |
| `ui/home/NanoMuseHome.kt` | Sambungkan callback `onOpenAgentProfile` dari `HermesChatScreen` ke rute `ROUTE_AGENT_PROFILE` (atau sheet/screen `AgentProfileScreen` dalam mode Hermes). |
| `ui/profile/AgentProfileScreen.kt` | Dukung mode `directCfg.enabled` (Hermes): baca nama, avatar mood, dan status dari `HermesServerStore`; ubah `PaneSwitch` menjadi **5 tab** (List, Shield, Monitor, Clock, Fingerprint); sambungkan tiap pane ke data Hermes. |
| `server/HermesServerClient.kt` & `server/HermesServerModels.kt` | Tambah model & parser untuk `/api/activity` (atau `/api/hermes/tool-calls`), `/api/memory`, `/api/reminders` / cron jika belum lengkap untuk 5 tab profil. |
| `server/HermesServerStore.kt` | Tambah state `activityTools` (gabungan riwayat endpoint + live `HermesTimelineEvent.Tool` dari semua thread yang ter-load, terurut terbaru dan ter-deduplikasi) serta action `refreshActivity()`. |

### B. Backend Adapter (`nanomuse/hermes_adapter/` & `nanomuse/server/`)

| File | Rencana Perubahan |
| :--- | :--- |
| `nanomuse/hermes_adapter/state_store.py` | Tambah helper query read-only untuk mengambil daftar tool calls terbaru lintas session dari `state.db` (lengkap dengan `id`, `ts`, `thread_id`, `tool`, `title`, `summary`, `status`). |
| `nanomuse/hermes_adapter/feed.py` & `service.py` | Ekspos riwayat tool calls terstruktur melalui `/api/activity` (atau field khusus `tool_calls`) agar client Android dapat menampilkan log lintas sesi tanpa harus membuka satu per satu thread. |
| `nanomuse/server/api.py` | Pastikan kontrak response `/api/activity` (atau endpoint baru) kompatibel mundur dengan Web UI (`FeedScreen.tsx`). |

---

## 4. Roadmap Implementasi Bertahap

### Phase 1 — Chat Parity: `MuseHeader`, Bubble Chat & Sembunyikan Tool Call Inline
- [x] Ganti header `HermesChatScreen.kt` menjadi `MuseHeader` dengan `AgentAvatarDisc` (mengikuti `hermesState.status` → mood `idle`/`working`/`waiting`/`error`) dan `MuseNamePill`.
- [x] Pindahkan judul side-chat ke chip `under` di `MuseHeader` dan tambahkan callback `onOpenProfile` saat avatar/pill diklik.
- [x] Filter `HermesTimelineEvent.Tool` dari daftar item yang dirender di `LazyColumn` chat utama.
- [x] Bungkus `HermesTimelineEvent.Assistant` dan `HermesStreamingBubble` dengan `Surface` bubble rounded bergaya Muse, pertahankan `ReasoningFold` (`Thinking...`) di bagian atas bubble, dan tambahkan `TimeDivider` antar pesan yang berjeda waktu.

### Phase 2 — Halaman Profil Karakter 5 Tab (`AgentProfileScreen` Mode Hermes)
- [x] Perbarui `PaneSwitch` di `AgentProfileScreen.kt` dari 4 tab menjadi 5 tab ikon: List (`Activity`), Shield (`Approvals`), Monitor (`Browser / Live VNC`), Clock (`Daily / Cron`), Fingerprint (`Soul & Memory`).
- [x] Hubungkan header `AgentProfileScreen` (avatar, nama, status `online`/`working`/`waiting`) ke `HermesServerStore` saat `directCfg.enabled` aktif.
- [x] Implementasikan **Tab 1 (`Activity`)** versi Hermes: tampilkan daftar tool call yang dikelompokkan per tanggal (`Today`, `Nov 17`, dst.), lengkap dengan ikon kategori tool (`terminal`, `browser`, `memory`, `files`, dll.), judul, ringkasan, dan waktu.
- [x] Implementasikan **Tab 2 (`Approvals`)** dari `hermesState.pendingApprovals`, **Tab 3 (`Monitor`)** untuk membuka Live VNC server, **Tab 4 (`Daily`)** untuk jadwal cron Hermes, dan **Tab 5 (`Soul & Memory`)** untuk memori Hermes.

### Phase 3 — Backend Agregasi Tool Calls Lintas Sesi (`hermes_adapter`)
- [x] Tambah fungsi pembacaan riwayat tool call lintas session di `nanomuse/hermes_adapter/state_store.py` (mode read-only SQLite).
- [x] Hubungkan ke `feed.py` / `service.py` agar `/api/activity` mengembalikan item tool call terstruktur untuk `HermesServerStore.refreshActivity()`.
- [x] Gabungkan dan deduplikasi data `/api/activity` dengan live event `HermesTimelineEvent.Tool` di `HermesServerStore.kt`.

### Phase 4 — Verifikasi & Pengujian
- [x] Tambah/perbarui unit test Android di `android/src/android/app/src/test/java/io/github/nanomuse/server/` untuk parsing activity tool calls & deduplikasi state.
- [x] Jalankan build & test Gradle di `android/src/android` (`./gradlew testDebugUnitTest --tests "io.github.nanomuse.server.*"`).
- [x] Jalankan test backend Python (`uv run --extra dev pytest -q tests/test_hermes_adapter.py`) untuk memastikan endpoint `hermes_adapter` tidak memecahkan Web UI.
- [ ] Verifikasi visual langsung di emulator/HP: chat utama bersih tanpa card tool call, bubble asisten + `Thinking...` rapi, avatar header muncul, dan klik avatar membuka profil 5 tab dengan tool calls di Tab 1.
