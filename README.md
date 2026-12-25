# Paperlight

> **v1.3.0** — Ultra-lightweight, zero-dependency, open-source Android ebook reader (MIT License).

Paperlight is an offline-first ebook reader built for **instant loading**, **buttery-smooth page turns**, **low memory usage (2 GB RAM friendly)**, and **clean typography** — with no ads, no analytics, no accounts, and no `INTERNET` permission.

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

## What's New in v1.2.0

- **Dramatically Faster PDF Loading:**
  - **Zero-copy PDF opening:** Opens SAF `content://` and local PDFs directly via `ContentResolver.openFileDescriptor` (`ParcelFileDescriptor`) instead of copying entire multi-MB PDFs into cache before displaying page 1.
  - **Fast first-paint + on-demand zoom sharpening:** Renders unzoomed pages at crisp `1.0×` display width (capped at 1440px in `ARGB_8888` as required by Android `PdfRenderer`), defers adjacent-page prefetch by 80ms so page 1 paints immediately, and automatically upgrades to `1.75×` high-res when zoomed in.
- **Chronological Chapter Progress in Contents:**
  - Pinned a bottom footer on the **Contents** dialog showing your chronological chapter position across all chapters in the book (e.g., `Chapter 12 of 48  ·  25%`), plus a **Jump #** button to jump directly to any chronological chapter — while keeping every novel's original TOC chapter titles and numbers completely intact and auto-scrolling to the active chapter.
- **UI & Layout Customizations:**
  - **Bookshelf Grid:** Choose `Auto`, `2`, `3`, or `4` columns and `Compact`, `Standard`, or `Spacious` card density (also accessible via long-pressing the grid/list button on the bookshelf).
  - **Repositionable Controls:** Move the Navigation Bar (`Bottom` / `Top`), the `+ Add` button (`Bottom Right` / `Bottom Left` / `Top Bar`), and the Reader Status Strip (`Bottom` / `Top`).
  - **Customizable Tap Zones:** Choose `Standard`, `Inverted`, or `One-Handed` tap zones across both text and PDF readers.
  - **Bookshelf Element Toggles:** Show or hide the Continue Reading card, author names on grid cards, cover progress badges, cover format tags (`EPUB`/`PDF`/`CBZ`), and header subtitle.
- **Offline Local Backup & Restore (`.json`):**
  - Export and restore your libraries, books, reading progress, favorites, bookmarks, reading history, and all UI/reader settings to a local JSON file via Android's document picker — 100% offline with zero third-party dependencies.

## What's New in v1.1.0

- **Cross-Device Installation Fixes (Android 5.0 – Android 15+):**
  - Replaced raw `<vector>` launcher icon with proper multi-density raster PNG `mipmap-*` icons (`mdpi`–`xxxhdpi`) plus API 26+ adaptive icons (`mipmap-anydpi-v26`) so PackageInstaller parses cleanly on Android 5–7 and all OEM ROMs.
  - Enabled APK Signature Schemes **v1 + v2 + v3** and added clean release keystore configuration (`keystore.properties` or environment variables) with `isDebuggable = false` and `android:installLocation="auto"`.
- **Faster, Smoother Reader Engine:**
  - **0ms tap-to-turn latency** (eliminated the 300ms double-tap wait in `ReaderEngineView`).
  - **Off-UI-thread `StaticLayout` & fast vertical pagination** with generation cancellation (zero UI jank on long chapters, slider drags, or rotations).
  - **1:1 interactive horizontal page drag** with live adjacent-page preview, subtle page edge shadow, and velocity-based snap/cancel.
  - **2-slot chapter prefetching** (previous + next chapter) and **3–6× faster buffered HTML parsing** (`HtmlLiteParser`).
  - **Instant in-place theme & slider updates** (no `Activity.recreate()` flash when switching themes or dragging font/spacing/margin sliders).
  - **Async file resolution & SQLite progress saving** (zero main-thread I/O or SAF copy ANRs).
  - **Async background rendering + 3-page LRU cache & prefetch** for both **PDF** and **CBZ** viewers, plus **natural numeric page sorting**, **pinch/double-tap zoom & pan**, and **left-edge brightness drag**.
- **Reader Features (all v1.0.0 features preserved):**
  - **Offline Read Aloud (Text-to-Speech)** with play/pause in the top HUD and speed presets (`0.75×` – `1.75×`) in the Display sheet.
  - **Immersive Fullscreen Mode**, **thin bottom reading progress bar**, and **estimated chapter reading time remaining** (`~Xm`).
  - **Search result highlighting** when jumping to in-book search matches.
  - **CBZ Manga Right-to-Left (RTL) Mode** toggle in the HUD & Settings.
  - **In-reader Margins, Brightness, and Auto-Scroll Speed sliders** right inside the Display sheet.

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
