# Changelog

All notable changes to **Paperlight eReader** (`v2.0.0` and newer) are documented in this file.

For earlier `v1.0.0` – `v1.3.5` builds (under the former `org.paperlight.reader` package), see [CHANGELOG_v1.md](CHANGELOG_v1.md).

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
