# Plan: Integrasi Fitur Feed nanoMuse dengan Plugin `hermes-muse-feed`

Tanggal: 2026-11-30  
Branch target: `my-fork` (`nanoMuse`)  
Pasangan repo plugin: `../hermes-muse-feed/` (dipasang ke `~/.hermes/plugins/muse-feed/`)

---

## 1. Latar Belakang & Gap Saat Ini

Di nanoMuse asli, tab **Feed** terdiri dari dua lapisan:
1. **Curated Feed Posts** (`GET /api/feed/posts`, `PUT /api/feed/instructions`, `POST /api/feed/posts/refresh`, `DELETE /api/feed/posts/{id}`): kartu bacaan yang ditulis agent berdasarkan *feed instructions*, memori, dan hasil riset/prompt user (mendukung like, *Discuss* ke chat, dan info provenance).
2. **Background Activity** (`GET /api/feed`): ringkasan hasil cron dan background task.

Saat ini pada mode `NANOMUSE_ENGINE=hermes`:
- `nanomuse/hermes_adapter/feed.py` baru menjembatani lapisan #2 (`cron/executions.db` dan `kanban.db`), belum membaca storage Feed Posts bersama dari plugin Hermes.
- Di Android, `FeedTab.kt` masih terikat pada `FeedStore` lokal perangkat dan belum membaca `/api/feed/posts` dari `HermesServerStore` saat `directCfg.enabled` aktif.

---

## 2. Kontrak Bersama dengan Plugin `hermes-muse-feed`

Plugin `hermes-muse-feed` (di repo terpisah `hermes-muse-feed/`) menjadi *source of truth* penulis Feed di `~/.hermes/feed.db` (SQLite WAL). `nanoMuse` hanya membaca dan mengelola interaksi UI (like, hapus, simpan *feed instructions*, dan pemicu *Write now*) terhadap database yang sama.

### Skema Bersama `~/.hermes/feed.db`
- **Tabel `feed_posts`**:
  - `id` (TEXT PK), `title` (TEXT), `body` (TEXT), `category` (TEXT: `research` | `summary` | `briefing` | `idea` | `update`), `icon` (TEXT), `tags_json` (TEXT), `source_thread` (TEXT), `source_prompt` (TEXT), `source_channel` (TEXT), `liked` (INTEGER 0/1), `created_at` (TEXT ISO-8601), `archived` (INTEGER 0/1).
- **Tabel `feed_settings`**:
  - `key` (TEXT PK: `instructions`, `daily`, `time`, `auto_post_mode`), `value` (TEXT), `updated_at` (TEXT).

---

## 3. Peta Perubahan di `nanoMuse`

### A. Backend Adapter (`nanomuse/hermes_adapter/` & `nanomuse/server/`)

| File | Rencana Perubahan |
| :--- | :--- |
| `nanomuse/hermes_adapter/feed.py` | Tambah pembaca/penulis `~/.hermes/feed.db` (SQLite WAL): `feed_posts()`, `set_feed_instructions(instructions, daily, time)`, `toggle_like(post_id)`, `delete_feed_post(post_id)`, dan helper pemicu `write_feed_posts()`. |
| `nanomuse/hermes_adapter/service.py` | Override `feed_posts()`, `set_feed_instructions(...)`, `write_feed_posts()`, `delete_feed_post(...)`, dan tambah `like_feed_post(...)` di `HermesMuseService`; broadcast event WS `{"kind": "feed"}` setiap kali ada post baru/update. |
| `nanomuse/server/api.py` | Tambah endpoint `POST /api/feed/posts/{post_id}/like` (jika belum ada) agar status like tersinkron lintas Web & Android. |

### B. Android (`android/src/android/app/src/main/java/io/github/nanomuse/`)

| File | Rencana Perubahan |
| :--- | :--- |
| `server/HermesServerModels.kt` | Tambah `HermesFeedPost`, `HermesFeedPostsSnapshot`, dan `HermesFeedInstructions`. |
| `server/HermesServerClient.kt` | Tambah `feedPosts()`, `updateFeedInstructions(...)`, `refreshFeedPosts()`, `deleteFeedPost(id)`, dan `toggleFeedLike(id)`. |
| `server/HermesServerStore.kt` | Tambah state `feedPosts`, `feedInstructions`, `feedDaily`, `feedTime`, `refreshingFeed` serta aksi `refreshFeed()`, `triggerWriteFeedNow()`, `saveFeedInstructions(...)`, `toggleFeedLike(...)`, `deleteFeedPost(...)`. |
| `ui/feed/FeedTab.kt` | Saat `directCfg.enabled` aktif: render kartu dari `hermesState.feedPosts` dengan tampilan asli Muse (heading waktu, kartu putih/dark surface dengan ikon kategori, judul, body Markdown, footer *like · discuss · info*). Klik *Discuss* mengirim konteks kartu ke chat Hermes aktif lalu pindah ke tab Chat; tombol sliders membuka sheet edit *Feed instructions* + jadwal harian + tombol *Write now*. |
| `ui/home/NanoMuseHome.kt` | Pastikan `FeedTab` memicu `HermesServerStore.refreshFeed()` saat dibuka dan mendukung *Discuss* yang mengarah ke `HermesChatScreen`. |

### C. Web UI (`web/src/screens/FeedScreen.tsx`)
- Verifikasi kontrak `/api/feed/posts`, `PUT /api/feed/instructions`, `POST /api/feed/posts/refresh`, dan `DELETE /api/feed/posts/{id}` tetap kompatibel 100% dengan Web UI yang sudah ada.

---

## 4. Roadmap Implementasi Bertahap

### Phase 1 — Backend Bridge `~/.hermes/feed.db` (`hermes_adapter`)
- [ ] Implementasikan `HermesFeedStore` di `nanomuse/hermes_adapter/feed.py` (kompatibel penuh dengan skema `~/.hermes/feed.db` dari plugin `hermes-muse-feed`).
- [ ] Override `feed_posts()`, `set_feed_instructions()`, `write_feed_posts()`, dan `delete_feed_post()` di `HermesMuseService`.
- [ ] Sinkronkan `set_feed_instructions(daily, time)` dengan `hermes cron` (atau delegasikan ke CLI/tool plugin `hermes-muse-feed`).
- [ ] Tambah unit test di `tests/test_hermes_adapter.py`.

### Phase 2 — Android Feed Store & Client (`HermesServerStore`)
- [ ] Tambah model `HermesFeedPost` & `HermesFeedPostsSnapshot` di `HermesServerModels.kt`.
- [ ] Tambah method REST feed di `HermesServerClient.kt` dan state + reducer di `HermesServerStore.kt` (termasuk reaksi terhadap frame WS `kind: "feed"`).
- [ ] Tambah unit test parsing & state feed di `HermesServerStoreTest.kt`.

### Phase 3 — Android `FeedTab.kt` Mode Hermes
- [ ] Sambungkan `FeedTab.kt` ke `HermesServerStore` saat `directCfg.enabled` aktif (tampilan kartu, like, delete, info provenance, dan *Discuss* → prefill/kirim ke chat Hermes).
- [ ] Sambungkan sheet *Feed settings* ke `PUT /api/feed/instructions` dan tombol *Write now* ke `POST /api/feed/posts/refresh`.

### Phase 4 — Verifikasi End-to-End
- [ ] Uji prompt di Android/Telegram yang memicu `muse_feed_post` dari plugin `hermes-muse-feed`, pastikan kartu langsung muncul di Web UI (`FeedScreen.tsx`) dan Android (`FeedTab.kt`).
- [ ] Uji tombol *Write now*, edit *Feed instructions*, *Like*, *Delete*, dan *Discuss*.
- [ ] Jalankan `uv run --extra dev pytest -q tests/test_hermes_adapter.py` dan `./gradlew testDebugUnitTest --tests "io.github.nanomuse.server.*"`.
