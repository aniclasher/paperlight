# Paperlight eReader

> **v2.2.0** — Ultra-lightweight, zero-dependency, open-source Android ebook reader (MIT License).

Paperlight eReader (installed on device as **Paperlight**, package `org.paperlight.ereader`) is an offline-first ebook reader built for **instant loading**, **smooth page turns**, **low memory usage**, and **clean typography** — with no ads, no analytics, no accounts, and no `INTERNET` permission.

## What's New in v2.2.0

- **Much faster large-chapter EPUB loading:** Eliminated O(N²) TOC-to-spine matching, replaced XML sanitization regexes with a linear zero-allocation fast path, cached `XmlPullParserFactory`, pre-sized ZIP reads, and unblocked first-chapter rendering from background font inspection.
- **Fault-tolerant EPUB/CBZ ZIP handling:** Added a pure-NIO `LenientZipArchive` fallback (with ZIP64 support) for duplicate Central Directory entries and automatic detection of nested wrapper folders containing `META-INF/container.xml`.
- **Zero-copy large `content://` EPUB & CBZ support:** Imports and reads multi-hundred-megabyte EPUB/CBZ files directly from seekable `ParcelFileDescriptor`s with zero bytes copied into cache.
- **Automatic cover & metadata repair:** Automatically backfills missing covers, titles, authors, and chapter counts for EPUBs imported on earlier versions without losing progress or bookmarks.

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
