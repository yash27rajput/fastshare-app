# Fast Share — Advanced Edition Security & Architecture Audit Report

## 1. Executive Summary
A full source-code audit was performed across the Fast Share Android application (`app/` module, `namespace = "com.example"`, `applicationId = "com.yash.win7shell"`, `minSdk = 24`, `compileSdk = 36.1`, `targetSdk = 36`). All existing screens, colors, themes, buttons, icons, navigation, layouts, typography, spacing, and animations were preserved **100% unchanged** under the UI Lock requirement.

All identified security, reliability, lifecycle, database, background-execution, and CI/CD issues were remediated directly in the existing codebase and verified by automated JVM/Robolectric unit tests and Debug APK compilation.

---

## 2. Threat Model & Entry Points Audited
| Entry Point | Trust Boundary | Risk Class Audited |
|---|---|---|
| Local HTTP Server (`LocalShareServer`, port 8080) | LAN browser -> Phone | PIN leakage in URLs/storage, brute-force, session hijacking, CORS exposure, path traversal, oversized uploads, XSS in portal |
| Local TCP Server (`LocalShareServer`, port 9090) | Peer device -> Phone | PIN brute-force, unverified partial file resume, silent corruption, storage exhaustion, socket leaks |
| QR Payload Generator & Parser (`QrCodeUtils`) | Local display/camera | PIN exposure in HTTP URL query strings |
| Room Database (`FastShareDatabase`) | Local app storage | Destructive schema migration losing user history, duplicate history entries |
| Background Transfer Execution | Android OS lifecycle (API 24–36) | OS killing long transfers, missing `dataSync` FGS declaration, WakeLock leaks, missing Android 13+ notification permission |
| Android Manifest Network Config | OS network stack | Global `android:usesCleartextTraffic="true"` |

---

## 3. Audit Findings & Remediation Status

| # | Severity | Area | Finding Before Fix | Remediation Applied | Status |
|---|---|---|---|---|---|
| 1 | High | Web Sharing Auth | 4-digit PIN was exposed in HTTP URL query strings (`/?pin=`, `/api/files?pin=`, `/download?pin=`, `/upload?pin=`) and stored in browser `sessionStorage`. | Replaced with `POST /api/auth` issuing cryptographically random 32-byte Bearer tokens stored strictly in JS memory. Native downloads use short-lived single-use opaque tickets from `POST /api/download-ticket`. `QrCodeUtils.buildWebQrPayload` now returns `http://<ip>:<port>` with no `?pin=`. | Fixed |
| 2 | High | Brute-Force & Rate Limiting | No failed-attempt tracking, lockout, or per-IP request throttling on HTTP or TCP PIN verification. | Added `WebAuthManager` with constant-time PIN comparison (`MessageDigest.isEqual`), 5-attempt brute-force lockout (60s with `429 Too Many Requests` + `Retry-After`), sliding-window per-IP rate limiting, and session expiration (15 min sliding / 60 min max). | Fixed |
| 3 | Medium | CORS & HTTP Security Headers | Responses emitted `Access-Control-Allow-Origin: *` on authenticated routes and lacked security headers. | Removed wildcard CORS on all responses and added `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, and `Cache-Control: no-store`. | Fixed |
| 4 | Medium | Global Cleartext Traffic | `AndroidManifest.xml` set `android:usesCleartextTraffic="true"` globally across the app. | Replaced with `res/xml/network_security_config.xml` setting `<base-config cleartextTrafficPermitted="false">` and permitting cleartext only for `localhost`/`127.0.0.1` loopback checks. Browser-to-phone LAN HTTP remains honestly documented as plaintext local-LAN traffic. | Fixed |
| 5 | High | Unverified Partial Resume | TCP resume checked only `.part` file length without verifying file identity or partial integrity; corrupted `.part` files could corrupt resumed transfers. | Implemented `PartialTransferMetadata` (`.meta` sidecars storing `transferId`, `fileName`, `sizeBytes`, `prefixBytes`, `prefixSha256`) verified before replying `RESUME:<offset>`, plus full-file SHA-256 verification on completion. | Fixed |
| 6 | Medium | Path Confinement & Partial Uploads | Web uploads wrote directly into `ReceivedFiles/` and relied only on filename sanitization without canonical directory confinement. | Added `NetworkUtils.ensureFileInsideDir()` canonical path guard on all file destinations and partial files; web uploads now stream into `.partial` first and atomically move to `ReceivedFiles/` only on completion. | Fixed |
| 7 | High | Background Transfer Reliability | No Foreground Service existed; Android Doze/background limits could terminate long transfers when switching apps or turning off the screen. | Added `TransferForegroundService` with `foregroundServiceType="dataSync"`, Android 8+ low-importance `NotificationChannel`, live progress + Cancel action, Android 13+ `POST_NOTIFICATIONS` request, and bounded `PARTIAL_WAKE_LOCK` released immediately on stop/destroy. | Fixed |
| 8 | Medium | Transfer Lifecycle & Duplicate Prevention | Starting a new transfer cancelled the old coroutine without awaiting socket closure; duplicate send clicks could overlap transfers. | Serialized send lifecycle via `Mutex` + `cancelAndJoin()` + synchronized socket closure in `LocalShareClient`; added active transfer signature deduplication in `FastShareViewModel`. | Fixed |
| 9 | Medium | Network Reconnection & NSD Recovery | `NetworkCallback` updated IP state only and did not restart NSD discovery, re-register NSD service, or verify server health after Wi-Fi drops or IP changes. | Added `networkRecoveryMutex` reconnect logic in `FastShareViewModel` to verify/restart `LocalShareServer`, re-register NSD, and call `nsdManager.restartDiscovery()`, plus network-recovery polling in `LocalShareClient`. | Fixed |
| 10 | Medium | Room Database Migration & Deduplication | `FastShareDatabase` used `fallbackToDestructiveMigration(true)` without explicit migrations, had no persistent resume session table, and allowed duplicate history entries. | Upgraded to Room v2 with explicit non-destructive `MIGRATION_1_2`, added `transfer_sessions` table, added `transferKey` column + index, and enforced mutex-guarded deduplication in `TransferHistoryRepository`. | Fixed |
| 11 | Low | CI/CD Pipeline | `.github/workflows/android.yml` built the APK without running unit tests, caching Gradle, or installing `platforms;android-36.1`. | Updated workflow with Gradle caching, SDK 36/36.1 installation, `./gradlew :app:testDebugUnitTest`, `:app:assembleDebug`, and test-report + APK artifact uploads. | Fixed |

---

## 4. Changed & New Files

### New Files Added
- `app/src/main/java/com/example/network/WebAuthManager.kt` — Constant-time PIN auth, brute-force lockout, rate limiting, expiring bearer sessions, single-use download tickets.
- `app/src/main/java/com/example/network/PartialTransferMetadata.kt` — `.meta` sidecar persistence, prefix SHA-256 partial verification, safe abandoned-partial cleanup.
- `app/src/main/java/com/example/network/WebPortalHtml.kt` — Hardened browser portal HTML/JS (extracted from `LocalShareServer.kt` for modularity).
- `app/src/main/java/com/example/network/AndroidPermissionHelper.kt` — API 24–36 version-aware runtime permission helper.
- `app/src/main/java/com/example/service/TransferForegroundService.kt` — Android 8+/13+/14+ `dataSync` Foreground Service with bounded WakeLock.
- `app/src/main/java/com/example/data/local/TransferSessionEntity.kt` — Persistent resume session Room entity.
- `app/src/main/java/com/example/data/local/TransferSessionDao.kt` — DAO for resume sessions.
- `app/src/main/res/xml/network_security_config.xml` — Restricted cleartext network security config.
- `app/src/test/java/com/example/FastShareTransferTest.kt` — Automated TCP transfer, SHA-256, cancellation, interruption, resume, reconnect, and size-limit tests.
- `app/src/test/java/com/example/FastShareWebSecurityTest.kt` — Automated Web Sharing, PIN auth, lockout, rate limit, session expiry, and path confinement tests.
- `app/src/test/java/com/example/FastShareDatabaseAndSecurityTest.kt` — Automated Room deduplication, `MIGRATION_1_2`, API 24–36 permission, Foreground Service, and storage tests.

### Existing Files Modified
- `app/src/main/AndroidManifest.xml` — Added Foreground Service declaration (`dataSync`), required permissions, and `networkSecurityConfig`.
- `app/src/main/java/com/example/MainActivity.kt` — Added non-visual Android 13+ `POST_NOTIFICATIONS` permission launcher (UI layout untouched).
- `app/src/main/java/com/example/viewmodel/FastShareViewModel.kt` — Added Foreground Service binding, auto-reconnect NSD/server recovery, duplicate transfer prevention, clean cancelled-job awaiting, PIN-rotation session revocation, and `SecureRandom` PIN generation.
- `app/src/main/java/com/example/network/LocalShareServer.kt` — Integrated `WebAuthManager`, verified partial resume, configurable max transfer size, atomic web uploads, security headers, and session persistence callbacks.
- `app/src/main/java/com/example/network/LocalShareClient.kt` — Synchronized socket lifecycle, network-recovery auto-resume, validated resume offsets, and clean cancellation.
- `app/src/main/java/com/example/network/NetworkUtils.kt` — Added `ensureFileInsideDir()` canonical confinement check and `hasSufficientStorage()` with safety margin.
- `app/src/main/java/com/example/network/NsdDiscoveryManager.kt` — Added `restartDiscovery()` for clean post-reconnect discovery reset.
- `app/src/main/java/com/example/network/QrCodeUtils.kt` — Removed `?pin=` from Web QR HTTP URLs and stopped propagating query PINs on HTTP URLs.
- `app/src/main/java/com/example/data/local/FastShareDatabase.kt` — Upgraded to v2 with `MIGRATION_1_2` and `TransferSessionEntity`.
- `app/src/main/java/com/example/data/local/TransferHistoryEntity.kt` — Added indexed `transferKey` column.
- `app/src/main/java/com/example/data/local/TransferHistoryDao.kt` — Added deduplication queries.
- `app/src/main/java/com/example/data/repository/TransferHistoryRepository.kt` — Added mutex-guarded deduplication, safe error handling, and transfer session persistence.
- `app/proguard-rules.pro` — Kept `com.example.service.**` for release builds.
- `app/src/test/java/com/example/ExampleRobolectricTest.kt` — Updated web QR test to verify PINs are never embedded in HTTP URLs.
- `.github/workflows/android.yml` — Upgraded CI workflow with unit tests, SDK 36/36.1 setup, Gradle caching, and artifacts.
- `README.md` — Updated documentation, security notes, and build/test commands.

### Removed Files
- **None removed during this audit pass.** All existing source, resource, icon, splash, theme, and Gradle wrapper files in the workspace were verified as actively referenced and necessary (prior cleanup had already removed stray `/public` assets).

---

## 5. Known Limitations & Honest Security Disclosures
1. **Local Wi-Fi HTTP Transport (Web Sharing):** Embedded browser Web Sharing operates over plaintext HTTP on the local Wi-Fi/Hotspot LAN because browsers reject untrusted self-signed HTTPS certificates on dynamic private LAN IPs without manual CA installation. Fast Share does **not** claim HTTP traffic is encrypted; the browser portal explicitly advises using Web Sharing only on trusted local networks.
2. **Physical Device & OEM Matrix Testing:** Automated tests ran on local JVM + Robolectric (API 36). Manufacturer-specific battery optimization (Xiaomi MIUI, Samsung OneUI, Oppo/Vivo ColorOS), multi-device mDNS/NSD multicast routing across routers, and physical Wi-Fi Hotspot interfaces require physical multi-device testing.
3. **App-to-App QR URI (`fastshare://`):** The local app-to-app QR code (`fastshare://ip:port?pin=...`) continues to embed the short session PIN so two nearby Fast Share phones can pair with one camera scan; this URI is decoded purely in memory by ZXing and is never sent over HTTP or browser history.
