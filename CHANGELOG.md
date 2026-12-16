# Fast Share — Changelog

## Audit, Security, Reliability & Performance Upgrade (Strict UI Lock Preserved)

### Security
- **FileProvider Hardening (`app/src/main/res/xml/file_paths.xml`, `MainActivity.kt`):** Removed broad `<external-path path="." />`, `<files-path path="." />`, `<cache-path path="." />`, `<external-files-path>`, and `<external-cache-path>` entries. Scoped `FileProvider` strictly to `<files-path name="received_files" path="ReceivedFiles/" />` and enforced canonical path confinement + `.partial` exclusion in `openReceivedFile`.
- **Backup & Data Extraction Rules (`backup_rules.xml`, `data_extraction_rules.xml`):** Replaced unconfigured template files with strict Android allowlist rules preserving only non-sensitive UI preferences (`datastore/fast_share_settings.preferences_pb`), excluding databases, peer IPs, partial transfer artifacts, and received files, with `disableIfNoEncryptionCapabilities="true"` on cloud backup.
- **Web Sharing & Session Security (`WebAuthManager.kt`, `LocalShareServer.kt`):**
  - Bound download tickets to their issuing session token so `POST /api/logout` immediately revokes active download tickets.
  - Capped non-consumed Range download ticket reuse to 8 hits per ticket.
  - Added strict line-length framing (`readAsciiLineStrict`) returning `414 URI Too Long` for oversized HTTP request lines and `431 Request Header Fields Too Large` for oversized headers.
  - Added `Content-Security-Policy` header on HTTP portal and API responses.
- **TCP Slowloris & Concurrency Hardening (`LocalShareServer.kt`):** Moved TCP protocol validation, JSON parsing, size checks, rate limiting, and PIN authentication ahead of `incomingUploadGate`, added a 10-second handshake timeout, and tracked every accepted TCP/HTTP socket in `activeSockets` for guaranteed cleanup.

### File Transfer Reliability & Networking
- **Checkpointed Prefix + Tail Partial Resume (`PartialTransferMetadata.kt`, `LocalShareServer.kt`):** Added atomic `.meta.tmp` -> `.meta` writes, periodic 4 MB checkpoints, `verifiedBytes` + 64 KB tail SHA-256 verification, and safe truncation of unverified trailing bytes before resuming.
- **Network Diagnostics (`LocalShareClient.kt`):** Added clear routing/client-isolation error diagnostics for `NoRouteToHostException`, `SocketTimeoutException`, and `ConnectException`.
- **NSD Lifecycle & MulticastLock Safety (`NsdDiscoveryManager.kt`):** Synchronized lifecycle operations with `stateLock`, guaranteed `MulticastLock` release on discovery exceptions/failures, added `discoveryGeneration` guard against stale resolve callbacks, and fixed Kotlin 2.5 expression-body return warnings.

### Performance (Low-End Devices)
- **Adaptive Buffer Allocation (`LocalShareServer.kt`, `LocalShareClient.kt`):** Reduced transfer buffer ceiling to `128 KB` on `LOW_END` devices while retaining `512 KB` (`256 KB` Web download) on mid/high-end devices.
- **Lightweight Storage Probe (`DeviceCapabilityDetector.kt`):** Reduced startup I/O probe from `2 MB` to `512 KB` (`64 KB` block) and skipped it when usable cache space is below `64 MB`.

### Configuration & Dependency Cleanup
- Removed unused `google-services` and `secrets` Gradle plugins from `build.gradle.kts` and `app/build.gradle.kts`.
- Cleaned 25+ unused library/version entries from `gradle/libs.versions.toml` and removed dead commented dependencies from `app/build.gradle.kts`.
- Replaced obsolete `GEMINI_API_KEY` placeholder in `.env.example`.

### Testing & Documentation
- Expanded automated Robolectric test suite from 34 to **42 passing tests** across all 5 test classes.
- Updated `README.md` and generated `AUDIT_REPORT.md`, `BUG_FIX_REPORT.md`, `SECURITY_AUDIT.md`, `PERFORMANCE_REPORT.md`, `TEST_REPORT.md`, `BUILD_REPORT.md`, and `CHANGELOG.md`.
