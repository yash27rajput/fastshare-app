# Fast Share — Complete A-to-Z Source Code Audit Report

**Project:** Fast Share — Advanced Edition (`com.aistudio.fastshare.kxvqzm`, namespace `com.example`)  
**SDK Targets:** `minSdk = 24` (Android 7.0), `compileSdk = 36` (`minorApiLevel = 1`), `targetSdk = 36` (Android 16)  
**UI Lock Status:** **Strictly Enforced** — Zero layout, color, typography, icon, logo, navigation, animation, spacing, dialog, or splash screen changes were made.

---

## 1. Scope of Inspected Files
Every core module and configuration file in the repository was audited directly against source:
- **Build & Config:** `build.gradle.kts`, `app/build.gradle.kts`, `settings.gradle.kts`, `gradle/libs.versions.toml`, `.env.example`, `.github/workflows/android.yml`, `app/proguard-rules.pro`, `metadata.json`.
- **Android Manifest & XML Resources:** `AndroidManifest.xml`, `res/xml/file_paths.xml`, `res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`, `res/xml/network_security_config.xml`, `res/values/themes.xml`, `res/values-v31/themes.xml`, `res/values/strings.xml`.
- **Application & ViewModel:** `MainActivity.kt`, `viewmodel/FastShareViewModel.kt`, `service/TransferForegroundService.kt`.
- **Networking & Web Sharing:** `network/LocalShareServer.kt`, `network/LocalShareClient.kt`, `network/WebAuthManager.kt`, `network/WebPortalHtml.kt`, `network/PartialTransferMetadata.kt`, `network/NetworkUtils.kt`, `network/NsdDiscoveryManager.kt`, `network/AndroidPermissionHelper.kt`.
- **Persistence & Optimization:** `data/local/FastShareDatabase.kt`, `TransferHistoryDao.kt`, `TransferHistoryEntity.kt`, `TransferSessionDao.kt`, `TransferSessionEntity.kt`, `data/repository/SettingsRepository.kt`, `TransferHistoryRepository.kt`, `optimization/DeviceCapabilityDetector.kt`, `optimization/SmartPerformanceEngine.kt`.
- **Automated Tests:** All 5 test classes under `app/src/test/java/com/example/`.

---

## 2. Summary of Verified Findings & Resolutions

| Area | Verified Finding | Severity | Resolution |
|---|---|---|---|
| **FileProvider** | `file_paths.xml` exposed `<external-path path="." />`, `<files-path path="." />`, `<cache-path path="." />`, `<external-files-path>`, and `<external-cache-path>`, while the app only shares completed files in `filesDir/ReceivedFiles/`. | **High** | Scoped `file_paths.xml` strictly to `<files-path name="received_files" path="ReceivedFiles/" />` and added canonical path confinement + `.partial` exclusion in `MainActivity.openReceivedFile`. |
| **Backup & Data Extraction** | `backup_rules.xml` and `data_extraction_rules.xml` were unconfigured Android templates, allowing Auto Backup / device transfer of Room DB (peer IPs/sessions) and `.partial` files. | **High** | Configured strict Android allowlist rules retaining only non-sensitive UI preferences (`datastore/fast_share_settings.preferences_pb`) with `disableIfNoEncryptionCapabilities="true"` on cloud backup; verified zero `FullBackupContent` Lint Vital errors. |
| **Partial Transfer Resume** | `PartialTransferMetadata` only validated the initial 256 KB prefix hash and wrote `.meta` non-atomically once at 256 KB, risking blind appends onto unverified or corrupted trailing bytes on crash/interrupt. | **High** | Added atomic `.meta.tmp` -> `.meta` writes, periodic 4 MB checkpoints, `verifiedBytes` + 64 KB tail SHA-256 verification, and safe truncation of unverified trailing bytes before resuming. |
| **TCP Concurrency & DoS** | `LocalShareServer` acquired the single `incomingUploadGate` permit before parsing headers, checking rate limits, or authenticating PIN, and only tracked sockets after handshake — allowing one idle socket to stall all incoming transfers. | **High** | Tracked all accepted TCP/HTTP sockets immediately in `activeSockets` (guaranteed cleanup on `stop()`/`cancelActiveTransfer()`), enforced a 10s handshake timeout, and moved protocol/JSON/size/rate-limit/PIN validation ahead of `incomingUploadGate`. |
| **Web Session & Ticket Security** | `WebAuthManager.revokeSession` did not revoke issued download tickets, and Range download tickets had no per-ticket reuse cap. | **Medium** | Bound download tickets to their issuing `sessionToken`, revoked them automatically on logout, verified active session on ticket use, and capped Range hits at 8 per ticket. |
| **HTTP Request Parsing & Headers** | `readAsciiLine` silently truncated oversized request/header lines instead of rejecting them; HTTP responses lacked `Content-Security-Policy`. | **Medium** | Added `readAsciiLineStrict` returning `414 URI Too Long` / `431 Request Header Fields Too Large` on oversized lines, and added a strict `Content-Security-Policy` header compatible with `WebPortalHtml`. |
| **NSD MulticastLock Leak & Races** | `NsdDiscoveryManager.startDiscovery` leaked `MulticastLock` if `discoverServices()` threw or failed, and lacked synchronization / generation guards for stale resolve callbacks. | **Medium** | Synchronized lifecycle methods with `stateLock`, guaranteed `releaseMulticastLock()` on all failure paths, and added a `discoveryGeneration` guard against stale resolve callbacks. |
| **Low-End Performance** | Transfer loops unconditionally allocated `512 KB` buffers even on `LOW_END` devices, and startup storage benchmarking wrote `2 MB` every launch. | **Low** | Sized buffers adaptively (`128 KB` ceiling on `LOW_END`, `512 KB`/`256 KB` on mid/high-end), reduced startup probe to `512 KB` (`64 KB` buffer), and skipped probe when free space `< 64 MB`. |
| **Unused Plugins & Dependencies** | Root/app Gradle files applied unused `google-services` and `secrets` plugins, `.env.example` had an unused Gemini placeholder, and `libs.versions.toml` contained 25+ unused library entries. | **Low** | Removed unused `google-services` and `secrets` plugins, cleaned `app/build.gradle.kts` and `libs.versions.toml` to active dependencies only, and updated `.env.example`. |

---

## 3. Verified Baseline Strengths (Preserved Intact)
- **Android 7.0 – Android 16 Compatibility:** `minSdk = 24`, `targetSdk = 36`, zero broad storage permissions (`READ_EXTERNAL_STORAGE` / `READ_MEDIA_*` absent), `FOREGROUND_SERVICE_DATA_SYNC` declared once alongside `android:foregroundServiceType="dataSync"`, `POST_NOTIFICATIONS` gated to API 33+.
- **Exact Filename Preservation:** Incoming files, SAF multi-file picks, Android Share Intents, and Web uploads preserve original filenames (including `+` characters) and use `uniqueDestinationFile` to avoid overwriting completed files.
- **Database Integrity:** Room v2 with explicit non-destructive `MIGRATION_1_2` and deduplicated `transferKey` indexing.
- **Honest Feature Note:** QR pairing UI was previously removed per user design requirements; per Section 1 (UI Lock), no UI screens or dialogs were altered or re-introduced. Local discovery uses NSD (`_fastshare._tcp.`), manual IP connection, and local-network Web Sharing.
