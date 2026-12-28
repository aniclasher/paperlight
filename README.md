# Paperlight eReader

> **v2.3.0** — Ultra-lightweight, zero-dependency, open-source Android ebook reader (MIT License).

Paperlight eReader (installed on device as **Paperlight**, package `org.paperlight.ereader`) is an offline-first ebook reader built for **instant loading**, **smooth page turns**, **low memory usage**, and **clean typography** — with no ads, no analytics, no accounts, and no `INTERNET` permission.

## What's New in v2.3.0

- **Text selection, copying & highlights:** Long-press to select text in **Modern Rich** or **Browser WebView (Fallback)** with a theme-matched floating action bar (**Copy**, **Define**, **Find**, and 5 highlight colors: Yellow, Green, Blue, Pink, Orange). Tap any highlight to recolor, add a note, copy, define, or delete.
- **Tabbed Contents / Highlights / Bookmarks:** Jump directly to saved highlights and bookmarks across chapters from inside the Contents dialog.
- **Offline-first dictionary lookup:** Look up selected words via installed system dictionaries (`ACTION_DEFINE`, ColorDict, `ACTION_PROCESS_TEXT`), **Find in Book**, **Copy**, or explicit user-tapped **Wiktionary** / **Web Search** — still with **zero `INTERNET` permission**.
- **Backup v2 & safe optimizations:** Highlights are included in local JSON backups (backward-compatible with v1), alongside reduced-allocation parser/search loops, `RGB_565` cover JPEG decoding, and explicit R8 `@JavascriptInterface` keep rules.

See [CHANGELOG.md](CHANGELOG.md) for `v2.0.0+` changes, and [CHANGELOG_v1.md](CHANGELOG_v1.md) for archived `v1.0.0` – `v1.3.5` release notes.

## Highlights

- **Tiny Footprint:** ~570 KB release APK (including 4 bundled SIL OFL 1.1 serif fonts, ~194 KB uncompressed, and high-resolution multi-density icons) with **zero third-party runtime dependencies**.
- **Privacy by Design:** Zero `INTERNET` permission, zero ads, zero telemetry, zero trackers.
- **Low-RAM Friendly:** Direct native `Canvas` + `StaticLayout` rendering (**Modern Rich**, with optional offline **Browser WebView** fallback), lazy per-chapter ZIP/byte-offset streaming, reusable bitmap page-turn transition buffers, optional **Low RAM Mode** (`RGB_565` bitmaps, 6 MB cover cache cap, instant turns), and SQLite WAL mode.
- **Typography:** 4 bundled static serif fonts (**EB Garamond**, **Libre Baskerville**, **Lora**, **Crimson Pro**), embedded EPUB `.ttf`/`.otf` font support, custom font import, and missing-font alerts.
- **Zero-Copy Library Storage:** Remembers direct file paths (and persistable SAF URIs) instead of duplicating books inside app storage. Removing a book never deletes your original file unless you explicitly check *"Also delete the original file from storage"*.
- **Supported Formats:** `EPUB` (2 & 3), `TXT` (chunk-streamed), `MD`, `FB2`, `PDF` (native `PdfRenderer` with zero-copy open, dark-mode filter, async prefetch, and pinch zoom), and `CBZ` (async prefetch, zoom, natural sort, Manga RTL mode).

## Building a Shareable APK

Build from the command line with JDK 17, Android SDK 35, and Gradle (avoid sharing Android Studio's Run-button debug APK, which sets `android:testOnly="true"` and fails to install on other devices):

```sh
gradle assembleRelease
```

To sign with your own release keystore (required for consistent in-place updates; **never commit your keystore or `keystore.properties` to Git**), create a `keystore.properties` file in the project root:

```properties
storeFile=/path/to/paperlight-ereader-release.jks
storePassword=your_store_password
keyAlias=paperlight-ereader
keyPassword=your_key_password
```

The built APK is written to `app/build/outputs/apk/release/app-release.apk`.

## Notes

- Repository: `paperlight-ereader` · Application ID: `org.paperlight.ereader` · Launcher name: **Paperlight**
- Bundled font licenses are included in [`app/src/main/assets/fonts/OFL_LICENSES.txt`](app/src/main/assets/fonts/OFL_LICENSES.txt).

## License

Released under the [MIT License](LICENSE).
