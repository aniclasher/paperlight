# Changelog

All notable changes to **Paperlight eReader** (`v2.0.0` and newer) are documented in this file.

For earlier `v1.0.0` – `v1.3.5` builds (under the former `org.paperlight.reader` package), see [CHANGELOG_v1.md](CHANGELOG_v1.md).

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
