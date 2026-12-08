# Fast Share — Bug Fix Report

This report catalogs every functional, concurrency, network, storage, database, and security bug identified and fixed during the Fast Share Advanced Edition audit.

---

## 1. Transfer Management & Concurrency Fixes

### BUG-01: Overlapping Sockets When Starting a New Transfer After Cancellation
- **Root Cause:** `FastShareViewModel.sendSelectedFilesToDevice()` called `sendJob?.cancel()` asynchronously without closing the active TCP socket first or awaiting coroutine termination before launching a new transfer.
- **Fix:** Added `sendLifecycleMutex` in `FastShareViewModel`, invoked `shareClient.cancelActiveSend()` + `previous.cancelAndJoin()` before launching the new transfer, and synchronized `activeSocket` ownership and cleanup inside `LocalShareClient`.

### BUG-02: Duplicate Concurrent Transfers & Duplicate History Entries
- **Root Cause:** Repeated taps on a target device could start duplicate sends of the same file batch, and retry/callback paths had no unique key to prevent inserting duplicate rows in `transfer_history`.
- **Fix:** Added active transfer signature deduplication (`buildTransferSignature`) in `FastShareViewModel`, added an indexed `transferKey` column to `TransferHistoryEntity`, and enforced mutex-guarded deduplication by `transferKey` and 3-second recent-duplicate window in `TransferHistoryRepository`.

### BUG-03: Unvalidated Resume Offset Could Corrupt Files
- **Root Cause:** `LocalShareServer` accepted any `.part` file whose length was `1 until totalBytes` without verifying that the file name, total size, or previously written bytes matched the incoming file. `LocalShareClient` also did not reject out-of-range `RESUME:` offsets.
- **Fix:** Added `PartialTransferMetadata` (`.meta` sidecar storing `transferId`, `fileName`, `sizeBytes`, `prefixBytes`, `prefixSha256`). Before issuing `RESUME:<offset>`, the server validates identity + recomputes the prefix SHA-256. Any mismatch or corruption discards `.part`/`.meta` and restarts cleanly from byte 0. `LocalShareClient` validates `resumeOffset in 0L until file.sizeBytes`.

### BUG-04: Incomplete Web Uploads Left Partial Files in `ReceivedFiles/`
- **Root Cause:** `LocalShareServer.handleWebUpload()` streamed directly into `ReceivedFiles/` instead of a temporary staging file.
- **Fix:** Web uploads now stream into `ReceivedFiles/.partial/<id>.part` and are moved atomically to `NetworkUtils.uniqueDestinationFile(receivedDir, fileName)` only after receiving the exact `Content-Length`.

---

## 2. Auto-Reconnect & Network Compatibility Fixes

### BUG-05: NSD Discovery & Local Server Did Not Recover After Wi-Fi Disconnect / IP Change
- **Root Cause:** `ConnectivityManager.NetworkCallback` only refreshed IP text and never restarted NSD discovery, re-registered NSD service, or checked whether `LocalShareServer` sockets remained alive.
- **Fix:** Added `networkRecoveryMutex` tracking `wasNetworkReady` and `lastKnownIp`. On network restoration or IP change, `FastShareViewModel` verifies `shareServer.isHealthy()` (restarting if needed), re-registers the NSD service, and calls `nsdManager.restartDiscovery()`.

### BUG-06: Sender Failed Too Early During Transient Wi-Fi Drops
- **Root Cause:** `LocalShareClient` retried with a fixed sleep without checking if local Wi-Fi/Hotspot connectivity had returned yet.
- **Fix:** Added `isNetworkAvailable` callback and `waitForNetworkRecovery()` polling loop in `LocalShareClient` so interrupted sends wait for local network recovery before reconnecting and resuming from the receiver's verified byte offset.

---

## 3. Background Transfer & Android Version Compatibility Fixes

### BUG-07: Transfers Could Be Killed in Background / Screen-Off State
- **Root Cause:** No `ForegroundService` or bounded `WakeLock` existed for active transfers, and Android 13+ `POST_NOTIFICATIONS` permission was never requested.
- **Fix:** Implemented `TransferForegroundService` (`android:foregroundServiceType="dataSync"` for Android 14+, low-importance `NotificationChannel` for Android 8+, Cancel action, bounded `PARTIAL_WAKE_LOCK` released immediately on stop/destroy), bound it to `FastShareViewModel.activeTransfer`, and added `AndroidPermissionHelper` + non-visual `POST_NOTIFICATIONS` runtime request in `MainActivity` for API 33+.

---

## 4. Security & Storage Fixes

### BUG-08: PIN Exposed in HTTP URLs & Browser `sessionStorage`
- **Root Cause:** `QrCodeUtils.buildWebQrPayload` appended `/?pin=XXXX`, and the web portal passed `?pin=` on `/api/files`, `/download`, and `/upload` while persisting PIN in `sessionStorage`.
- **Fix:** Implemented `WebAuthManager` + `POST /api/auth` issuing expiring 32-byte random Bearer tokens stored strictly in JS memory, single-use opaque download tickets via `POST /api/download-ticket`, PIN-free Web QR URLs, and immediate session invalidation when regenerating PIN or stopping the server.

### BUG-09: Missing Brute-Force Protection & Rate Limiting
- **Root Cause:** Unlimited wrong PIN guesses were allowed over HTTP and TCP.
- **Fix:** Enforced 5-attempt lockout (60s, `429 Too Many Requests` / `RATE_LIMITED`) and sliding-window per-IP rate limiting in `WebAuthManager`, using constant-time PIN comparison (`MessageDigest.isEqual`) and `SecureRandom` for 4-digit PIN generation.

### BUG-10: Missing Canonical Path Confinement & Configurable Size Cap
- **Root Cause:** Destination paths lacked canonical containment validation, and there was no configurable maximum file size hook.
- **Fix:** Added `NetworkUtils.ensureFileInsideDir()` canonical path check, `NetworkUtils.hasSufficientStorage()` safety-margin storage check, and `getMaxTransferBytes` enforcement returning `FILE_TOO_LARGE` (TCP) / `413 Payload Too Large` (HTTP).

### BUG-11: Destructive Room Migration Risk
- **Root Cause:** `FastShareDatabase` relied exclusively on `fallbackToDestructiveMigration(true)` without real migration SQL.
- **Fix:** Upgraded database to v2 with an explicit `MIGRATION_1_2` preserving all existing v1 `transfer_history` records while adding `transferKey` and `transfer_sessions`.
