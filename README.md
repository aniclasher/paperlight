# Paperlight eReader

> **v1.3.5** — Ultra-lightweight, zero-dependency, open-source Android ebook reader (MIT License).

Paperlight eReader (installed on device as **Paperlight**) is an offline-first ebook reader built for **instant loading**, **smooth page turns**, **low memory usage**, and **clean typography** — with no ads, no analytics, no accounts, and no `INTERNET` permission.

## What's New in v1.3.5

- **Android 16 startup crash fix:** Fixed a launch `NullPointerException` (`DecorView.getWindowInsetsController() on a null object reference`) by applying window flags and system bar styling after `setContentView()` and ensuring `decorView` is initialized first.
- **Grouped Settings hub:** Reorganized Settings into **Appearance**, **Library & Layout**, **Reading & Controls**, **Performance & Engine**, and **Backup & Data** with live summaries, confirmation before clearing reading history, and dynamic app version display in **About**.
- **Cleaner library header:** Removed the subtitle under the **Paperlight** header and the uppercase library/sort banner during normal browsing (keeping `RESULTS (…)` during search and **Rescan Folder** for folder-linked libraries).
- **Low RAM Mode rename & defaults:** Renamed *2 GB RAM Safe Mode* to **Low RAM Mode** and set it off by default (with **Slide** page turns as the default).

See [CHANGELOG.md](CHANGELOG.md) for the full version history (`v1.0.0` – `v1.3.5`).

## Highlights

- **Tiny Footprint:** ~400 KB release APK (including 4 bundled SIL OFL 1.1 serif fonts, ~194 KB uncompressed) with **zero third-party runtime dependencies**.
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

To sign with your own release keystore (recommended for sharing across devices), create a `keystore.properties` file in the project root:

```properties
storeFile=/path/to/paperlight-ereader-release.jks
storePassword=your_store_password
keyAlias=paperlight
keyPassword=your_key_password
```

The built APK is written to `app/build/outputs/apk/release/app-release.apk`.

## Notes

- Repository name: `paperlight-ereader` (Android launcher label remains **Paperlight** and application ID stays `org.paperlight.reader` so upgrades preserve existing libraries and settings).
- Bundled font licenses are included in [`app/src/main/assets/fonts/OFL_LICENSES.txt`](app/src/main/assets/fonts/OFL_LICENSES.txt).

## License

Released under the [MIT License](LICENSE).
