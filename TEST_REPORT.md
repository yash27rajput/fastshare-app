# Fast Share — Automated Test Report

**Execution Command:**
```bash
ROBOLECTRIC_DEPENDENCY_DIR=/home/appuser/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7 \
  ./gradlew :app:testDebugUnitTest --no-daemon
```

**Environment:** JDK 21, Gradle 9.3.1, AGP 9.1.1, Robolectric 4.16.1, Android API 36 SDK  
**Overall Result:** **42 / 42 PASSED (0 failures, 0 errors, 0 skipped)**

---

## Suite Breakdown (All 5 Test Classes)

| Test Class | Tests | Passed | Failed | Skipped | Duration |
|---|---:|---:|---:|---:|---:|
| `com.example.ExampleRobolectricTest` | 6 | 6 | 0 | 0 | 11.231s |
| `com.example.FastShareDatabaseAndSecurityTest` | 9 | 9 | 0 | 0 | 1.399s |
| `com.example.FastShareTransferTest` | 11 | 11 | 0 | 0 | 2.381s |
| `com.example.FastShareUiAndCompatibilityTest` | 11 | 11 | 0 | 0 | 6.258s |
| `com.example.FastShareWebSecurityTest` | 5 | 5 | 0 | 0 | 0.285s |
| **Total** | **42** | **42** | **0** | **0** | **21.554s** |

---

## Verified Test Coverage Highlights
1. **FileProvider & Backup Security (`FastShareDatabaseAndSecurityTest`):**
   - Verifies `FileProvider.getUriForFile` grants URIs inside `filesDir/ReceivedFiles/` and throws `IllegalArgumentException` for files outside `ReceivedFiles/` or inside `cacheDir`.
   - Verifies `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` use strict allowlist rules including only `datastore/fast_share_settings.preferences_pb` with `disableIfNoEncryptionCapabilities="true"` on cloud backup.
   - Verifies Room deduplication by `transferKey`, `MIGRATION_1_2` legacy row preservation, `transfer_sessions` cleanup, API 24–36 permission mapping, Foreground Service progress/cancel lifecycle, and idempotent `NsdDiscoveryManager` lifecycle.
2. **File Transfer Reliability & Integrity (`FastShareTransferTest`):**
   - End-to-end TCP transfer with exact byte comparison and SHA-256 verification.
   - Corrupted SHA-256 trailer rejection and automatic partial file cleanup.
   - Interrupted TCP transfer resuming cleanly from verified offset without restarting.
   - **New:** Tail SHA-256 verification beyond the 256 KB prefix window, rejection of tail corruption, and automatic truncation of unverified trailing bytes back to `verifiedBytes`.
   - **New:** Zero-byte file and multi-file sequential TCP transfers preserving exact filenames.
   - **New:** Stalled unauthenticated TCP socket (Slowloris probe) failing to block concurrent valid transfers.
   - Direct peer transfer without PIN, transfer cancellation, transient disconnect recovery, max-size limit rejection (`FILE_TOO_LARGE`), and duplicate filename non-overwrite (`report_1.pdf`).
3. **Web Sharing & HTTP Security (`FastShareWebSecurityTest`):**
   - PIN brute-force 5-attempt lockout, sliding-window rate limit, IP-bound 64-char Bearer token issuance, and session expiration.
   - Query-parameter PIN (`?pin=`) rejection (`401`), single-use download ticket consumption, `206` Range download history tracking, path traversal upload sanitization, oversized upload rejection (`413`), and session invalidation.
   - **New:** Logout (`revokeSession`) immediately invalidating associated download tickets, and capping Range ticket reuse at 8 hits.
   - **New:** `Content-Security-Policy` header verification (`frame-ancestors 'none'`) and rejection of oversized HTTP request lines (`414`) and oversized HTTP header lines (`431`).
4. **UI Lock & Compatibility (`FastShareUiAndCompatibilityTest` & `ExampleRobolectricTest`):**
   - Verifies Send/Receive/History screens, swipe tab switching, Share Intent filename preservation (`+` sign preserved), manual IP connect dialog, hidden Web Share PIN toggle, bilingual Gujarati/English switching, multi-GB/TB formatting, IPv4 validation, and `SmartPerformanceEngine` defaults.

---

## Testing Environment Limitations (Transparent Disclosure)
- Automated tests execute on local JVM + Robolectric (API 36) using loopback sockets (`127.0.0.1`).
- Physical two-phone hardware testing over real Wi-Fi routers and carrier/OEM mobile hotspots (where AP/client isolation varies by router/manufacturer) cannot be executed inside this cloud build container and should be validated on two physical Android devices after installing `app/build/outputs/apk/debug/app-debug.apk`.
