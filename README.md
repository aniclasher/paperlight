# Paperlight

> **v1.3.4** — Ultra-lightweight, zero-dependency, open-source Android ebook reader (MIT License).

Paperlight is an offline-first ebook reader built for **instant loading**, **buttery-smooth page turns**, **low memory usage (2 GB RAM friendly)**, and **clean typography** — with no ads, no analytics, no accounts, and no `INTERNET` permission.

## What's New in v1.3.4

- **Accurate bottom seekbar positioning:** Seeking now uses the exact byte/character-weighted inverse of progress estimation across `EPUB`, `TXT`, `MD`, and `FB2` (including intra-chapter offset and in-place seeks within the current chapter) instead of mapping uniformly by spine index.
- **Accurate Contents chapter count & `Jump #`:** The Contents footer now counts actual displayed table-of-contents entries (instead of inflated raw spine file counts), and **Jump #** validates and jumps by TOC entry index.

See [CHANGELOG.md](CHANGELOG.md) for the full version history (`v1.0.0` – `v1.3.4`).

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
