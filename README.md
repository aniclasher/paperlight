# Paperlight

> **v1.3.3** — Ultra-lightweight, zero-dependency, open-source Android ebook reader (MIT License).

Paperlight is an offline-first ebook reader built for **instant loading**, **buttery-smooth page turns**, **low memory usage (2 GB RAM friendly)**, and **clean typography** — with no ads, no analytics, no accounts, and no `INTERNET` permission.

## What's New in v1.3.3

- **Fixed exponential line-height gaps on multi-line paragraphs:** Used native `StaticLayout` line spacing for all text-only chapters and made `TextLineSpacingSpan` idempotent using an immutable `FontMetricsInt` snapshot (plus `RelativeSizeSpan` scaling) on image/rule chapters, eliminating the Android 10 `fm` compounding bug that caused 1–2 lines per page with huge gaps.
- **Faster chapter transitions (especially in webnovels & 2 GB RAM Safe Mode):** Collapsed redundant empty `<p>&#160;</p>` spacer tags and duplicate trailing blank lines in `HtmlLiteParser`, removed per-line `getSpans()` allocations inside `TextLineSpacingSpan`, and enabled a single-slot text-only next-chapter prefetch in 2 GB RAM Safe Mode (~50 KB, zero cached bitmaps).
- **Fixed chronological chapter labels (`Chapter N`) in the status strip:** `EpubParser.chapterTitle()` now uses an O(1) TOC title map, extracts inline `<h1>` headings for unmapped spine files (e.g. broken NCX entries), and falls back via binary search to the active preceding TOC section instead of showing synthetic spine numbers. Status bar and bookmark labels omit leading `·` separators when a title is empty.
- **Bundled open-source light-novel fonts & smarter missing-font detection:** Added four lightweight static SIL OFL 1.1 serif fonts (**EB Garamond**, **Libre Baskerville**, **Lora**, and **Crimson Pro**, ~190 KB uncompressed total, with `OFL_LICENSES.txt`) selectable directly from the Display sheet (plus automatic matching when referenced by EPUB CSS). Expanded `EpubParser` fallback recognition for common desktop, monospace (`Consolas`, `Monaco`, `Menlo`, etc.), and CJK publisher font names (`KoPub*`, `Nanum*`, `Malgun*`, `Hiragino*`, `Yu Gothic/Mincho`, `MS Gothic/Mincho`, etc.) to eliminate noisy missing-font banners.

## What's New in v1.3.2

- **Search highlight fix in image-rich chapters**: Fixed a v1.3.1 regression where search match highlighting did not render in chapters containing inline images when line spacing was not `1.0x`.
- **Parser & format bug fixes**: Fixed UTF-16 `.txt` chapter slicing corruption and UTF-8 multi-byte boundary splits, fixed truncated FB2 `<binary>` Base64 covers spanning multiple XML chunks, and fixed off-by-one Markdown TOC heading levels.
- **Reader & gallery stability**: Synchronized CBZ page cache access, deferred CBZ neighbor prefetch for instant first-page paint, respected tap-zone modes across CBZ and WebView readers, fixed WebView Follow System Dark Mode + Condensed font + Bold text, moved Image Gallery SAF loading off the main thread, added tap-to-toggle chrome and proper Back navigation from Grid view, and guarded lifecycle callbacks against post-destroy leaks.
- **Crash, RAM & cleanup improvements**: Guarded cover palette hashing against `Int.MIN_VALUE`, dynamically resized `CoverCache` when toggling 2 GB RAM Safe Mode, tuned `onTrimMemory`, hoisted hot-path `Regex` allocations, and removed ~180 lines of dead import code and unused resources.

## What's New in v1.3.1

- **Fault-Tolerant EPUB XML & TOC Parsing:**
  - Strips leading noise/BOM, trailing non-XML junk after closing root tags (e.g. stray ```` ``` ```` markdown fences left by automated translation tools), and escapes bare `&` characters before XML parsing in `container.xml`, OPF, NCX, and EPUB 3 nav files.
  - Guards `parseNavToc()` and `parseNcxToc()` so a malformed table of contents never aborts opening a book or discards its title, author, chapter count, or cover image (falls back cleanly to the alternate TOC source or spine).
  - Updated font name normalization to preserve Unicode letters and digits so non-ASCII font family names match accurately.
- **Full Inline Image Rendering:**
  - Fixed inline images being pushed downward and clipped at the bottom margin when line spacing is greater than `1.0×` by anchoring `ScaledBitmapSpan` from the top of its line box, applying line spacing via a `LineHeightSpan` that skips replacement spans (images, rules, paragraph gaps), and clamping page-slice clipping inside vertical margins.
  - Sized inline image maximum height against the actual reader viewport height when available.

## What's New in v1.3.0

- **Book Information Dialog (Long-Press Menu):**
  - Added **Book Information** to every book's long-press menu showing cover, title, author, library, format, file size, chapter/page count, bookmarks, added/last-read dates, source path, and async EPUB Dublin Core metadata (publisher, language, published date, embedded fonts, description).
  - Includes a compact, space-saving **completion progress bar + percentage indicator** pinned at the bottom of the dialog.
- **Compact Floating Continue Reading Button:**
  - Replaced the large top Continue Reading card by default with a sleek **floating Continue pill** positioned directly above the `+ Add` button, displaying a mini cover thumbnail, shortened title, and completion percentage.
  - Choose between **Floating**, **Top Card (Classic)**, or **Hidden** in Settings or the quick layout menu (long-press the grid icon).
- **Title-Free Compact Grid Mode:**
  - **Compact** card density now hides book titles and authors below covers so more books fit cleanly on screen.
- **Embedded Book Font Support & Missing-Font Alerts:**
  - Automatically detects and extracts embedded `.ttf`/`.otf` fonts from EPUB files (`Book` font option + new `Condensed` system font in the Display sheet).
  - Inspects EPUB stylesheets on open and shows a non-blocking **Missing Book Font** notice with a quick **Load TTF** button whenever referenced fonts are missing or unsupported on Android.

## Highlights

- **Tiny Footprint:** ~260 KB release APK with **zero third-party dependencies**.
- **Privacy by Design:** Zero `INTERNET` permission, zero ads, zero telemetry, zero trackers.
- **Built for 2 GB RAM Devices:** Direct native `Canvas` + `StaticLayout` rendering (no WebView by default), lazy per-chapter ZIP/byte-offset streaming, reusable bitmap page-turn transition buffers, `RGB_565` Safe Mode, and SQLite WAL mode.
- **Zero-Copy Library Storage:** Remembers direct file paths (and persistable SAF URIs) instead of duplicating books inside app storage. Removing a book never deletes your original file unless you explicitly check *"Also delete the original file from storage"*.
- **Supported Formats:** `EPUB` (2 & 3), `TXT` (chunk-streamed), `MD`, `FB2`, `PDF` (native `PdfRenderer` with zero-copy open, dark-mode filter, async prefetch, and pinch zoom), and `CBZ` (async prefetch, zoom, natural sort, Manga RTL mode).

## Building a Shareable APK

Build from the command line with JDK 17, Android SDK 35, and Gradle (avoid sharing Android Studio's Run-button debug APK, which sets `android:testOnly="true"` and fails to install on other devices):

```sh
gradle assembleRelease
```

To sign with your own release keystore (recommended for sharing across devices), create a `keystore.properties` file in the project root:

```properties
storeFile=/path/to/paperlight-release.jks
storePassword=your_store_password
keyAlias=paperlight
keyPassword=your_key_password
```

The built APK is written to `app/build/outputs/apk/release/app-release.apk`.

## License

Released under the [MIT License](LICENSE).
