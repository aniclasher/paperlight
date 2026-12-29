# Changelog

All notable changes to **Paperlight eReader** (`v2.0.0` and newer) are documented in this file.

For earlier `v1.0.0` – `v1.3.5` builds (under the former `org.paperlight.reader` package), see [CHANGELOG_v1.md](CHANGELOG_v1.md).

---

## [v2.3.1] — 2026-12-29

### Fixed
- **WebView single-tap word selection:** Cancelled Chromium's pending long-press timer with `ACTION_CANCEL` when consuming short-tap `ACTION_UP` events in `WebViewReaderHost`, stopping phantom word selection ~500 ms after normal taps (especially on Android 16 / WebView 159+). Also treated `ACTION_POINTER_DOWN` as a non-tap gesture.
- **Native drag long-press cancellation:** Cancelled `GestureDetector`'s pending long-press timer in `ReaderEngineView` when starting page drags, edge brightness drags, or drags over an existing selection.
- **EPUB cover extraction fallbacks:** `EpubParser.readCoverBytes()` now falls back to case-insensitive paths, mismatched image extensions with the same stem (e.g., OPF declaring `images/cover.jpg` when the archive contains `images/cover.png`), manifest items mentioning `"cover"`, and archive image entries containing `"cover"`.
- **Stale cover auto-repair:** `MainActivity` now also triggers background EPUB metadata/cover repair when a stored `coverPath` points to a deleted or missing file.

### Verified
- Confirmed **Modern Rich** (`EngineMode.RICH`, ordinal `0`) remains the default rendering engine across fresh installs, missing preferences, and invalid ordinal values.

---

## [v2.3.0] — 2026-12-28

### Added
- **Text selection & floating action bar:** Long-press any word in **Modern Rich** or **Browser WebView (Fallback)** to select text with draggable handles and a theme-matched floating pill (**Copy**, **Define**, **Find**, and 5 one-tap highlight colors) that stays clear of handles and never triggers accidental page turns.
- **Persistent highlights & notes:** Highlight passages in **Yellow**, **Green**, **Blue**, **Pink**, or **Orange** (`DB_VERSION = 4` `highlights` table with `(book_id, chapter_index)` index). Tap any existing highlight to recolor, add/edit a short note, copy, define, or delete. Highlights persist cleanly across font/theme/engine changes and chapter reloads without shifting line spacing or interfering with search highlights.
- **Tabbed Contents / Highlights / Bookmarks dialog:** Browse all book highlights (color dot, quote snippet, note, chapter label) and bookmarks inside the Contents dialog with one-tap cross-chapter jump and independent row delete.
- **Offline-first dictionary lookup (`DictionaryDialog`):** Theme-matched bottom sheet for selected words/phrases with **System Dictionary** handler discovery (`ACTION_DEFINE`, ColorDict, `ACTION_PROCESS_TEXT`), **Find in Book**, **Copy Word**, and explicit user-tapped **Wiktionary** / **Web Search** links — keeping Paperlight at **zero `INTERNET` permission** with no background network traffic.
- **Backup schema v2:** `LocalBackupManager` exports and restores highlights (deduplicated) while staying 100% backward-compatible with v1 backups lacking a `highlights` array.

### Fixed
- **Highlights & Bookmarks list row taps:** Attached row click listeners directly and disabled focus stealing on row trash buttons so tapping any highlight or bookmark row jumps reliably across chapters.
- **Release R8 rules:** Added explicit `@JavascriptInterface` ProGuard keep rules for the `WebViewReaderHost` selection/highlight bridge.

### Performance
- **Zero-risk parser & cover optimizations:** Lazy-allocated overflow buffer in `LenientZipReader.inflateFromChannel()`, reduced tag/entity allocations in `HtmlLiteParser`, single-pass nested container/OPF discovery in `EpubParser`, `ignoreCase` `indexOf` search across `EpubParser`/`TxtParser`/`Fb2Parser`/`MarkdownParser` (plus reused slice buffer in `TxtParser`), `ThreadLocal<XmlPullParserFactory>` in `Fb2Parser`, `RGB_565` JPEG decoding in `CoverCache`, and transactional DB cleanup/cached column indices in `BookDatabase`.

---

## [v2.2.0] — 2026-12-27

### Added
- **Lenient zero-copy ZIP reader (`LenientZipArchive`):** Positional `FileChannel` ZIP parser with ZIP64 support that gracefully handles archives containing duplicate Central Directory entries (falling back automatically when Android's `ZipFile` throws `invalid CEN header (duplicate entry)`).
- **Zero-copy `content://` EPUB & CBZ import and reading:** Opens seekable SAF/Downloads `ParcelFileDescriptor`s directly for `EPUB` and `CBZ` (matching `PDF`), avoiding full multi-hundred-megabyte cache copies on import and open. Falls back cleanly to a cached probe copy only for non-seekable streams.
- **Automatic metadata & cover self-healing:** Existing `EPUB` library entries missing their cover thumbnail or chapter count (e.g., imported on an older version before parsing succeeded) are automatically repaired in the background without losing reading progress, bookmarks, or favorites.

### Fixed
- **Nested wrapper directory EPUBs:** `EpubParser` now locates `META-INF/container.xml` inside nested parent folders (or falls back to the shallowest `.opf` entry) instead of failing with *"No readable chapters found."*
- **Duplicate-entry EPUBs/CBZs:** Opening, reading, cover extraction, Book Info, and Image Gallery now work seamlessly on archives with duplicate ZIP entry names.
- **Large covers:** Raised cover image entry read cap from `8 MB` to `16 MB` before downsampling.

### Performance
- **Faster large-chapter EPUB opening:** Replaced O(N²) TOC-to-spine fallback matching with shared O(1) `SpineLookup` maps, replaced `BARE_AMP_REGEX` XML sanitization with a zero-allocation-when-clean linear scanner, cached `XmlPullParserFactory` via `ThreadLocal`, pre-sized ZIP reads, added fast paths for `resolvePath()` / `urlDecode()` / `findEntry()`, used single-pass OPF attribute parsing and font entry scanning, and precompiled CSS font regexes.
- **Unblocked initial chapter render:** `ReaderActivity` now loads and renders the active chapter immediately after `parser.open()`, running EPUB font inspection concurrently off the critical path.

---

## [v2.1.0] — 2026-12-27

### Performance
- **Parallel batch imports & single SQLite transaction:** `BookImporter.importDiscovered()` and `importUrisBatch()` now extract book metadata and cover thumbnails in parallel (up to 4 threads, capped at 2 in Low RAM Mode), insert all imported books in one transaction (`BookDatabase.insertBooksBatch()`), and throttle UI progress updates (~80 ms) instead of spamming the main thread per file.
- **Indexed & O(1) duplicate detection:** Added `idx_books_source_key` (DB v3) and `BookDatabase.getAllSourceKeys()` so folder and whole-device scans perform a single query with O(1) `HashSet` lookups instead of N+1 full table scans.
- **Zero-copy PDF `content://` imports:** Opens SAF PDFs directly via `ContentResolver.openFileDescriptor()` for `PdfRenderer` cover/page-count extraction instead of copying the entire PDF into `cacheDir`.
- **Probe-file reuse & larger stream buffers:** Increased opaque `content://` stream buffers from `16 KB` to `128 KB` (in both `BookImporter` and `BookSource`), combined `DISPLAY_NAME` + `SIZE` into one query (skipping duplicates before copying), and reused the freshly imported probe file directly as `active_book` (`current.src` marker) so opening a book immediately after importing never copies it a second time.
- **Faster scans & CBZ cover extraction:** Replaced `CBZ` entry sorting/list allocation with a single-pass count + lexicographical min scan, and checked file extensions before `stat()`/`length()` in `scanWholeDevice()`.

---

## [v2.0.0] — 2026-12-27

### Breaking Changes
- **New package name / application ID:** Changed from `org.paperlight.reader` to **`org.paperlight.ereader`**.
- **Dedicated release signing key:** Signed with a new 4096-bit RSA release keystore (instead of the Android Debug certificate used in `v1.x`).
  - *Upgrading from `v1.x`:* Because both the package name and signing key changed, `v2.0.0` installs as a fresh app alongside `v1.x`. Export a `.json` backup from **Settings → Backup & Data** in `v1.x`, install `v2.0.0`, restore your backup, and uninstall `v1.x`.

### Changed
- **Renamed project & repository to Paperlight eReader (`paperlight-ereader`):** Updated documentation, **About** card, sample welcome guide, backup validation messages, and `LICENSE` copyright notice (Android launcher/header label remains **Paperlight**).
- **Redesigned app logo & launcher icons:** New deep teal-slate (`#162D2D`) open glowing book with rising amber light beam, 4-point star, and bookmark ribbon — including adaptive icons, Android 13+ monochrome themed icon, in-app badge logo, and supersampled legacy PNGs (`mdpi`–`xxxhdpi`).
- **Separate changelogs:** Archived `v1.0.0` – `v1.3.5` history in [CHANGELOG_v1.md](CHANGELOG_v1.md) and started a clean changelog for `v2.0.0+`.
- **Hardened `.gitignore` & build warnings:** Added `*.p12`, `*.pfx`, `*.pem`, `*.key`, `.env`, and `.env.*` ignore rules, and added a Gradle warning if `assembleRelease` falls back to debug signing when no release keystore is configured.

### Fixed
- **Dynamic backup `appVersion`:** Replaced the hardcoded `"1.3.2"` in `LocalBackupManager` JSON exports with the app's actual `versionName` (while continuing to accept older `"Paperlight"` backup files on restore).
- **Sample welcome guide & documentation:** Removed stale references to the removed *Classic Fast* engine, corrected the **History** tab toggle location (`Settings -> Library & Layout`), and updated APK size, version, and signing details in `README.md`.
