# Fast Share — Android Source Project (Advanced Edition)

Fast Share is a local-network Android file-sharing application built with Kotlin and Jetpack Compose. It supports nearby-device NSD discovery, QR and manual IP pairing, high-speed streaming TCP file transfers with verified byte-offset resume and SHA-256 integrity checking, two-way browser-based Web Sharing over local Wi-Fi/Hotspot, background Foreground Service transfers, Room transfer history, and bilingual (Gujarati / English) UI.

---

## Project Details
- **Application Module:** `app`
- **Namespace:** `com.example`
- **Application ID:** `com.yash.win7shell` *(preserved unchanged for in-place update compatibility)*
- **Minimum SDK:** API 24 (Android 7.0)
- **Target / Compile SDK:** API 36 (minor API level 1)
- **JDK:** 17

---

## Build & Test Instructions

### Prerequisites
- JDK 17 (Temurin or equivalent)
- Android SDK with `platforms;android-36`, `build-tools;36.0.0`, and `platform-tools`
- Debug keystore (`debug.keystore` at repository root; generated automatically by CI if absent)

### Run Automated Unit & Robolectric Tests
```bash
./gradlew :app:testDebugUnitTest
```

### Build Debug APK
```bash
./gradlew :app:assembleDebug
```
The Debug APK is output to:
`app/build/outputs/apk/debug/app-debug.apk`

### Release Signing
Release builds require a valid signing keystore and environment variables `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD`. Never commit release keystores or passwords to version control.

---

## Architecture & Key Capabilities
- **Streaming TCP Engine (`LocalShareServer` / `LocalShareClient`):**
  - Buffered streaming I/O supporting arbitrarily large files without loading files into RAM (default unlimited; supports configurable max size limit).
  - Pre-transfer storage space validation with safety margin and non-overwriting destination naming.
  - Verified partial resume via `.meta` sidecars (`fileName`, `sizeBytes`, `prefixSha256`) and full-file SHA-256 verification on completion.
  - Synchronized socket lifecycle cleanup and automatic network-recovery retry/resume.
- **Hardened Web Sharing (`WebAuthManager` / `WebPortalHtml`):**
  - Two-way browser upload and download over local Wi-Fi/Hotspot (`http://<device-ip>:8080`).
  - PIN authentication via `POST /api/auth` issuing expiring 32-byte random Bearer session tokens stored strictly in browser memory (never in URL query parameters or `sessionStorage`).
  - Short-lived single-use download tickets (`POST /api/download-ticket`) for native browser downloads.
  - Constant-time PIN verification, 5-attempt brute-force lockout (`429 Too Many Requests`), per-IP sliding-window rate limiting, canonical path confinement, and HTTP security headers.
  - **Transport Note:** Local LAN Web Sharing runs over plaintext HTTP because browsers reject untrusted self-signed certificates on dynamic LAN IPs. Use Web Sharing only on trusted local networks.
- **Background Transfer Management (`TransferForegroundService`):**
  - `foregroundServiceType="dataSync"` Foreground Service with Android 8+ `NotificationChannel`, Android 13+ `POST_NOTIFICATIONS` handling, progress + Cancel notification action, and bounded `PARTIAL_WAKE_LOCK` released immediately when transfers end.
- **Persistence (`FastShareDatabase` v2 + DataStore):**
  - Explicit non-destructive Room `MIGRATION_1_2` preserving existing transfer history.
  - Deduplicated transfer history (`transferKey` index) and persistent `transfer_sessions` resume state.
  - Zero-permission SAF (`OpenMultipleDocuments`, `OpenDocumentTree`) and Android Photo Picker (`PickMultipleVisualMedia`).

---

## Documentation Reports
- `AUDIT_REPORT.md` — Complete security & architecture audit findings and file inventory.
- `BUG_FIX_REPORT.md` — Detailed catalog of root causes and fixes applied.
- `TEST_REPORT.md` — Automated JVM/Robolectric test results (24/24 passed) and physical-device test checklist.
- `.github/workflows/android.yml` — Automated CI workflow running unit tests and building Debug APKs.
