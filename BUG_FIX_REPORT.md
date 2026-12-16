# Fast Share — Verified Bug Fix Report

All bugs below were verified directly in the project source code, fixed without changing any UI, and validated with automated JUnit/Robolectric tests.

---

## Bug 1: Unverified Trailing Bytes & Non-Atomic Sidecar Writes on Partial Resume
- **Files:** `app/src/main/java/com/example/network/PartialTransferMetadata.kt`, `app/src/main/java/com/example/network/LocalShareServer.kt`
- **Root Cause:** `PartialTransferMetadata.validatePartialForResume` previously checked only the first 256 KB prefix hash (`prefixSha256`) and resumed at `partFile.length()`. Additionally, `.meta` files were written non-atomically via `writeText` only once at 256 KB and on clean interruption. A mid-transfer crash or corruption past 256 KB could cause data to be appended onto corrupted or unverified trailing bytes.
- **Fix:**
  - Switched `.meta` writes to atomic `.meta.tmp` -> `renameTo(.meta)` writes and cleaned stray `.meta.tmp` files.
  - Added `verifiedBytes`, `tailOffset`, `tailBytes`, and `tailSha256` (last 64 KB) to `PartialTransferMeta`.
  - Added periodic 4 MB checkpointing during TCP streaming receives (`CHECKPOINT_INTERVAL_BYTES`).
  - Updated `validatePartialForResume` to validate both prefix and tail SHA-256 hashes, reject tail corruption (`0L`), and safely truncate any unverified bytes past `verifiedBytes` via `RandomAccessFile.setLength(targetOffset)` before resuming.

## Bug 2: Single Idle TCP Socket Blocking All Legitimate Incoming Transfers (Upload Gate DoS) & Untracked Sockets
- **File:** `app/src/main/java/com/example/network/LocalShareServer.kt`
- **Root Cause:** The TCP accept loop wrapped the entire `handleTcpClient(client)` call in `incomingUploadGate.withPermit { ... }`, and `activeSockets.add(socket)` was only called after handshake/approval. One stalled or unauthenticated socket held the global permit for up to 30s (blocking legitimate transfers) and could not be closed by `stop()` or `cancelActiveTransfer()`.
- **Fix:**
  - Added every accepted TCP and HTTP socket to `activeSockets` immediately on handler entry with guaranteed removal/close in `finally`.
  - Enforced a 10-second `HANDSHAKE_TIMEOUT_MS` for initial protocol/header reads.
  - Validated protocol version, JSON metadata, file size limits, rate limit, and PIN **before** acquiring `incomingUploadGate`.

## Bug 3: Silent Truncation of Oversized HTTP Request Lines and Headers
- **File:** `app/src/main/java/com/example/network/LocalShareServer.kt`
- **Root Cause:** `readAsciiLine` stopped reading at `maxLength` and returned the truncated substring, leaving remaining bytes in the stream to be misinterpreted as subsequent HTTP headers.
- **Fix:** Added `readAsciiLineStrict` returning a typed `LineReadResult` (`Line`, `Eof`, `TooLong`). Oversized HTTP request lines now return `414 URI Too Long`, oversized HTTP headers return `431 Request Header Fields Too Large`, and oversized TCP handshake lines return `MALFORMED_REQUEST`.

## Bug 4: Download Tickets Surviving Session Logout & Unbounded Range Ticket Reuse
- **File:** `app/src/main/java/com/example/network/WebAuthManager.kt`
- **Root Cause:** `DownloadTicket` was not linked to the issuing Bearer session token, so calling `POST /api/logout` (`revokeSession`) left active download tickets usable until expiry. Additionally, `Range` requests with `consume = false` could reuse a ticket indefinitely within its 60-second TTL.
- **Fix:** Bound every `DownloadTicket` to its `sessionToken`, purged session tickets inside `revokeSession`, checked that the issuing session is still active during `validateDownloadTicket`, and capped non-consumed Range hits at `MAX_RANGE_TICKET_USES = 8`.

## Bug 5: Wi-Fi `MulticastLock` Leak and Stale Callback Races in `NsdDiscoveryManager`
- **File:** `app/src/main/java/com/example/network/NsdDiscoveryManager.kt`
- **Root Cause:** If `NsdManager.discoverServices(...)` threw an exception or triggered `onStartDiscoveryFailed`, `releaseMulticastLock()` was never called, leaving the Wi-Fi MulticastLock held. Concurrent `startDiscovery`/`stopDiscovery` calls also lacked locking and allowed stale `ResolveListener` callbacks to mutate `_discoveredDevices`.
- **Fix:** Synchronized lifecycle operations with `stateLock`, guaranteed `releaseMulticastLock()` on every failure/exception path, and introduced an `AtomicInteger` `discoveryGeneration` token checked by all discovery and resolve callbacks.

## Bug 6: Broad FileProvider Paths & Missing `.partial` Exclusion in `openReceivedFile`
- **Files:** `app/src/main/res/xml/file_paths.xml`, `app/src/main/java/com/example/MainActivity.kt`
- **Root Cause:** `file_paths.xml` exposed entire external storage, cache, and internal root paths (`path="."`), and `openReceivedFile` passed `File(location)` directly to `FileProvider.getUriForFile`.
- **Fix:** Restricted `file_paths.xml` strictly to `<files-path name="received_files" path="ReceivedFiles/" />` and validated canonical path confinement inside `ReceivedFiles` while blocking `.partial` files in `MainActivity.openReceivedFile`.

## Bug 7: Unconfigured Backup/Extraction Templates & Release Lint Vital Compliance
- **Files:** `app/src/main/res/xml/backup_rules.xml`, `app/src/main/res/xml/data_extraction_rules.xml`
- **Root Cause:** Both XML files were default commented templates, permitting Android Auto Backup / device transfer of sensitive local databases and partial files.
- **Fix:** Configured strict Android allowlist rules (backing up only `datastore/fast_share_settings.preferences_pb`, automatically excluding databases, received files, `.partial`, sharedprefs, and external storage) verified with `:app:lintVitalRelease` passing with zero errors.

## Bug 8: Kotlin 2.5 Expression-Body Return Compiler Warnings
- **File:** `app/src/main/java/com/example/network/NsdDiscoveryManager.kt`
- **Root Cause:** Expression-body functions using `synchronized(stateLock) { ... return }` emitted Kotlin 2.5 forward-compatibility warnings.
- **Fix:** Converted `registerService` and `startDiscovery` to explicit block bodies, achieving zero Kotlin compiler warnings.
