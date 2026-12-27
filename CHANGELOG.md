# Changelog

All notable changes to Paperlight eReader are documented in this file.

## [Unreleased]

### Changed
- **Renamed project & repository to Paperlight eReader (`paperlight-ereader`):** Updated documentation, **About** card, sample welcome guide, backup validation messages, and `LICENSE` copyright notice. Kept the Android launcher/header label as **Paperlight** and `applicationId` as `org.paperlight.reader` so upgrades keep existing user data.
- **Updated README to match v1.3.5:** Refreshed the version badge, **What's New**, release APK size (~400 KB including bundled fonts), Low RAM Mode naming/default, bundled font highlights, and keystore example.

### Fixed
- **Dynamic backup `appVersion`:** Replaced the hardcoded `"1.3.2"` in `LocalBackupManager` JSON exports with the app's actual `versionName` (while continuing to accept older `"Paperlight"` backup files on restore).
- **Sample welcome guide & code comments:** Removed stale references to the removed *Classic Fast* engine and corrected the **History** tab toggle location (`Settings -> Library & Layout`).

---

## [v1.3.5] — 2026-12-27

### Fixed
- **Startup crash on Android 16 (API 30+ `DecorView` ordering):** Moved `UiUtils.applySystemBars()` / `applyWindowFlags()` after `setContentView()` in `MainActivity`, `SettingsActivity`, and `ReaderActivity`, and ensured `window.decorView` is initialized before calling `window.insetsController` in `UiUtils`. This fixes the immediate launch `NullPointerException` (`DecorView.getWindowInsetsController() on a null object reference`) seen on Android 16 devices.

### Changed
- **Reorganized Settings into grouped categories:** Replaced the single long scrolling screen with a 2-level hub featuring **Appearance**, **Library & Layout**, **Reading & Controls**, **Performance & Engine**, and **Backup & Data**, complete with live status summaries, grouped cards with hairline dividers, preserved scroll position, back navigation to the hub, a confirmation dialog before clearing reading history, and dynamic app version display in the **About** card (fixing the previously hardcoded `v1.3.2`).
- **Cleaner library header:** Removed the subtitle line below the **Paperlight** title (and its unused **Show Header Subtitle** toggle in Settings) and removed the uppercase library/sort label (`MAIN LIBRARY (…) · RECENTLY READ`) during normal browsing while preserving `RESULTS (…)` during search and **Rescan Folder** for folder-linked libraries.
- **Low RAM Mode rename & default:** Renamed **2 GB RAM Safe Mode** to **Low RAM Mode** (and the reader engine badge to `· Low-RAM`) and turned it off by default for new installs and unset preferences (with **Slide** page turns as the default).

---

## [v1.3.4] — 2026-12-26

### Fixed
- **Accurate bottom seekbar positioning:** Added `seekPositionForProgress(fraction)` to `BookParser` and implemented exact byte/character-weighted inverses of `estimateProgress()` across `EpubParser` (binary search over cumulative spine bytes), `Fb2Parser`, `MarkdownParser`, and `TxtParser`. `ReaderActivity.seekCurrentBook()` now seeks directly to the matching chapter and proportional intra-chapter offset instead of mapping uniformly by spine index and resetting offset to `0` (which previously landed significantly behind the tapped position in books with frontmatter or illustration wrapper files).
- **In-place seek & rounding precision:** Seeking within the active chapter now calls `ReaderEngineView.seekToFraction()` directly without reloading the chapter, page seeks round to the nearest page across `ReaderEngineView` and PDF/CBZ readers, and HUD seekbar updates are guarded while dragging (`isUserSeeking`).
- **Accurate Contents chapter count & `Jump #`:** The pinned footer in the **Contents** dialog now counts the actual displayed table-of-contents entries (e.g. `Chapter 5 of 11`) instead of inflated raw spine file counts, and **Jump #** validates and jumps by TOC entry index rather than raw spine index. Books without an embedded TOC continue to list and jump across spine entries.

---

## [v1.3.3] — 2026-12-26

### What's New
- **Fixed exponential line-height gaps on multi-line paragraphs:** Used native `StaticLayout` line spacing for all text-only chapters and made `TextLineSpacingSpan` idempotent using an immutable `FontMetricsInt` snapshot (plus `RelativeSizeSpan` scaling) on image/rule chapters, eliminating the Android 10 `fm` compounding bug that caused 1–2 lines per page with huge gaps.
- **Faster chapter transitions (especially in webnovels & 2 GB RAM Safe Mode):** Collapsed redundant empty `<p>&#160;</p>` spacer tags and duplicate trailing blank lines in `HtmlLiteParser`, removed per-line `getSpans()` allocations inside `TextLineSpacingSpan`, and enabled a single-slot text-only next-chapter prefetch in 2 GB RAM Safe Mode (~50 KB, zero cached bitmaps).
- **Fixed chronological chapter labels in the status strip:** `EpubParser.chapterTitle()` now uses an O(1) TOC title map, extracts inline `<h1>` headings for unmapped spine files (e.g. broken NCX entries), and falls back via binary search to the active preceding TOC section instead of showing synthetic spine numbers (`Chapter N`). Status bar and bookmark labels omit leading `·` separators when a title is empty.
- **Bundled open-source light-novel fonts & smarter missing-font detection:** Added four lightweight static SIL OFL 1.1 serif fonts (**EB Garamond**, **Libre Baskerville**, **Lora**, and **Crimson Pro**, ~190 KB uncompressed total, with `OFL_LICENSES.txt`) selectable directly from the Display sheet (plus automatic matching when referenced by EPUB CSS). Expanded `EpubParser` fallback recognition for common desktop, monospace (`Consolas`, `Monaco`, `Menlo`, etc.), and CJK publisher font names (`KoPub*`, `Nanum*`, `Malgun*`, `Hiragino*`, `Yu Gothic/Mincho`, `MS Gothic/Mincho`, etc.) to eliminate noisy missing-font banners.

---

## [v1.3.2] — 2026-12-26

### What's New
- **Search highlight fix in image-rich chapters:** Fixed a v1.3.1 regression where search match highlighting did not render in chapters containing inline images when line spacing was not `1.0x`.
- **Parser & format bug fixes:** Fixed UTF-16 `.txt` chapter slicing corruption and UTF-8 multi-byte boundary splits, fixed truncated FB2 `<binary>` Base64 covers spanning multiple XML chunks, and fixed off-by-one Markdown TOC heading levels.
- **Reader & gallery stability:** Synchronized CBZ page cache access, deferred CBZ neighbor prefetch for instant first-page paint, respected tap-zone modes across CBZ and WebView readers (Standard, Inverted, and One-Handed), fixed WebView Follow System Dark Mode + Condensed font + Bold text, moved Image Gallery SAF loading off the main thread, added tap-to-toggle chrome and proper Back navigation from Grid view, and guarded lifecycle callbacks against post-destroy leaks.
- **Crash, RAM & cleanup improvements:** Guarded cover palette hashing against `Int.MIN_VALUE`, dynamically resized `CoverCache` when toggling 2 GB RAM Safe Mode, tuned `onTrimMemory`, hoisted hot-path `Regex` allocations, and removed ~180 lines of dead import code and unused resources.

---

## [v1.3.1] — 2026-12-26

### Fixed
- **Fault-tolerant EPUB XML & TOC parsing:**
  - Strips leading noise/BOM, trailing non-XML junk after closing root tags (e.g. stray ```` ``` ```` markdown fences left by automated translation tools), and escapes bare `&` characters before XML parsing in `container.xml`, OPF, NCX, and EPUB 3 nav files.
  - Guards `parseNavToc()` and `parseNcxToc()` so a malformed table of contents never aborts opening a book or discards its title, author, chapter count, or cover image (falls back cleanly to the alternate TOC source or spine).
  - Updated font name normalization to preserve Unicode letters and digits so non-ASCII font family names match accurately.
- **Full inline image rendering:**
  - Fixed inline images being pushed downward and clipped at the bottom margin when line spacing is greater than `1.0×` by anchoring `ScaledBitmapSpan` from the top of its line box, applying line spacing via a `LineHeightSpan` that skips replacement spans (images, rules, paragraph gaps), and clamping page-slice clipping inside vertical margins.
  - Sized inline image maximum height against the actual reader viewport height when available.

---

## [v1.3.0] — 2026-12-25

### What's New
- **Book Information dialog (long-press menu):**
  - Added **Book Information** to every book's long-press menu showing cover, title, author, library, format, file size, chapter/page count, bookmarks, added/last-read dates, source path, and async EPUB Dublin Core metadata (publisher, language, published date, identifier, subjects, embedded fonts, description).
  - Includes a compact **completion progress bar + percentage indicator** pinned at the bottom of the dialog.
- **Compact floating Continue Reading button:**
  - Replaced the large top Continue Reading card by default with a sleek **floating Continue pill** positioned directly above the `+ Add` button, displaying a mini cover thumbnail, shortened title, and completion percentage.
  - Choose between **Floating**, **Top Card (Classic)**, or **Hidden** in Settings or the quick layout menu (long-press the grid icon).
- **Title-free compact grid mode:**
  - **Compact** card density now hides book titles and authors below covers so more books fit cleanly on screen.
- **Embedded book font support & missing-font alerts:**
  - Automatically detects and extracts embedded `.ttf`/`.otf` fonts from EPUB files (`Book` font option + `Condensed` system font in the Display sheet's 2×3 font grid).
  - Inspects EPUB stylesheets on open and shows a non-blocking **Missing Book Font** notice with a quick **Load TTF** button whenever referenced fonts are missing or unsupported on Android.
  - Added toggles in Settings for **Use Book Embedded Fonts** and **Notify Missing Book Fonts**.

### Fixed
- **Avoided false-positive missing-font banner for `monospaced`:** Added the common EPUB CSS alias/typo `monospaced` to `isGenericOrSystemFont` in `EpubParser.kt`.

---

## [v1.2.0] — 2026-12-25

### What's New
- **Dramatically faster PDF loading:**
  - **Zero-copy PDF opening:** Opens SAF `content://` and local PDFs directly via `ContentResolver.openFileDescriptor` (`ParcelFileDescriptor`) instead of copying entire multi-MB PDFs into cache before displaying page 1.
  - **Fast first-paint + on-demand zoom sharpening:** Renders unzoomed pages at crisp `1.0×` display width (capped at 1440px in `ARGB_8888`, as required by Android `PdfRenderer`), defers adjacent-page prefetch by 80ms so page 1 paints immediately, and automatically upgrades to `1.75×` high-res when zoomed in.
- **Chronological chapter progress in Contents:**
  - Pinned a bottom footer on the **Contents** dialog showing chapter position (e.g. `Chapter 12 of 48 · 25%`), plus a **Jump #** button — keeping every novel's original TOC titles intact and auto-scrolling to the active chapter.
- **UI & layout customizations:**
  - **Bookshelf grid:** Choose `Auto`, `2`, `3`, or `4` columns and `Compact`, `Standard`, or `Spacious` card density (also accessible by long-pressing the grid/list button on the bookshelf).
  - **Repositionable controls:** Move the Navigation Bar (`Bottom` / `Top`), the `+ Add` button (`Bottom Right` / `Bottom Left` / `Top Bar`), and the Reader Status Strip (`Bottom` / `Top`).
  - **Customizable tap zones:** Choose `Standard`, `Inverted`, or `One-Handed` tap zones across both text and PDF readers.
  - **Bookshelf element toggles:** Show or hide the Continue Reading card, author names on grid cards, cover progress badges, cover format tags (`EPUB`/`PDF`/`CBZ`), and header subtitle.
- **Offline local backup & restore (`.json`):**
  - Export and restore libraries, books, reading progress, favorites, bookmarks, reading history, and all UI/reader settings to a local JSON file via Android's document picker — 100% offline with zero third-party dependencies.

### Fixed
- **Fixed blank PDF rendering (`RGB_565` → `ARGB_8888`):** Android's `PdfRenderer.Page.render()` strictly requires `Bitmap.Config.ARGB_8888` and throws `IllegalArgumentException` on `RGB_565`, which previously left unzoomed PDFs stuck on the loading spinner (and affected Low-RAM mode in v1.1.0). Also wrapped `page.close()` in a `finally` block and updated the PDF engine badge from `RGB_565` to `Low-RAM`.

---

## [v1.1.0] — 2026-12-25

### What's New
- **Cross-device installation fixes (Android 5.0–15+):** Multi-density PNG launcher icons (`mdpi`–`xxxhdpi`) + API 26+ adaptive icons, APK signing schemes **v1 + v2 + v3**, `isDebuggable = false`, `android:installLocation="auto"`, and optional release keystore config (`keystore.properties`).
- **Faster, smoother reader engine:** 0ms tap-to-turn latency, off-UI-thread `StaticLayout` + fast vertical pagination, 1:1 interactive horizontal page drag with shadow, 2-slot chapter prefetching, faster buffered HTML parsing, instant in-place theme & slider updates, and async file resolution & progress saving.
- **Improved PDF & CBZ viewers:** Async background rendering with 3-page LRU cache & prefetch, natural numeric page sorting, pinch/double-tap zoom & pan, left-edge brightness drag, and **CBZ Manga Right-to-Left (RTL) Mode**.
- **New features:** Offline **Read Aloud (Text-to-Speech)** with speed presets (`0.75×`–`1.75×`), **Immersive Fullscreen Mode**, thin bottom reading progress bar, estimated chapter reading time remaining (`~Xm`), search result highlighting, and in-reader Margins, Brightness, and Auto-Scroll Speed sliders.

### Fixed
- Fixed Display & Engine sheet overlapping behind the bottom HUD bar (moved elevation to the `ScrollView` and hid `bottomOverlay` while open).
- Fixed dark-mode text contrast in the `Search in Book` dialog input and dismissed the Display sheet on `hideHud()`.
- Fixed search highlight race with async `StaticLayout` builds, prevented `ACTION_CANCEL` from committing page/chapter turns, and invalidated custom font cache when `custom_font.ttf` is overwritten.
- Fixed TTS init-failure recovery, cancelled delayed post-chapter continuation on pause, and added the API 21+ `onError` overload.
- Guarded background bitmap eviction/clearing/release against UI-thread `onDraw()` races in `PdfReaderView` and `CbzReaderView`.
- Refreshed theme, CBZ RTL badge/row, and status bar state when returning from Settings (`onResume()`).
- Added `keystore.properties` to `.gitignore`.

---

## [v1.0.0] — 2026-12-25

### Initial Release
- Supports `EPUB`, `TXT`, `MD`, `FB2`, `PDF`, and `CBZ`.
- Zero-copy library storage (opens directly from file paths / persistable SAF URIs).
- Multiple libraries, Favorites, and toggleable History tab.
- Import Everything (Advanced) with Scan Whole Device or Pick Folder, filters, and selectable checklist.
- Full-screen zoomable Book Image Gallery (long-press any image or tap Images in the reader).
- 6 themes including Slate Dark, AMOLED, and Nord, plus Follow System Dark Mode.
- Optional delete-original-file checkbox when removing from library.
- MIT License — initial AI-generated open-source release.
