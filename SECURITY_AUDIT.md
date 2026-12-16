# Fast Share — Security Audit Report

**Scope:** Complete security review of Android manifest, FileProvider, backup/extraction rules, local TCP transfer engine, local HTTP Web Sharing server, authentication/session management, and file handling.

---

## 1. Local-Network Security Boundary (Transparent Disclosure)
Fast Share operates exclusively on local Wi-Fi or mobile hotspot networks without cloud servers or internet dependencies:
- **HTTP Web Sharing (`http://<device-ip>:8080`):** Runs over unencrypted HTTP on the local LAN because mobile and desktop browsers reject untrusted self-signed certificates on ephemeral private IP addresses. **HTTP connections are NOT TLS-encrypted** — Web Sharing is designed strictly for trusted local networks (home Wi-Fi, personal hotspot) and relies on PIN authentication, IP-bound expiring Bearer tokens, and user-controlled session revocation rather than claiming transport encryption.
- **Direct Peer TCP Sharing (`port 9090`):** Runs over local-network TCP with optional PIN verification, per-IP rate limiting, brute-force lockout, incoming approval prompt (when Auto-Accept is off), and full-file SHA-256 integrity verification.

---

## 2. Hardening Measures Implemented & Verified

### A. FileProvider Least-Privilege Confinement
- **Before:** `app/src/main/res/xml/file_paths.xml` exposed `<external-path path="." />`, `<files-path path="." />`, `<cache-path path="." />`, `<external-files-path path="." />`, and `<external-cache-path path="." />`.
- **After:** Strictly reduced to a single entry:
  `<files-path name="received_files" path="ReceivedFiles/" />`
- **Runtime Guard:** `MainActivity.openReceivedFile` verifies canonical confinement inside `File(context.filesDir, "ReceivedFiles")` via `NetworkUtils.ensureFileInsideDir` and explicitly rejects any file inside `ReceivedFiles/.partial/`.
- **Verification:** `FastShareDatabaseAndSecurityTest` verifies `FileProvider.getUriForFile` succeeds for completed files in `ReceivedFiles/` and throws `IllegalArgumentException` for internal root and cache files.

### B. Backup & Data Extraction Security (Android 7–16)
- **Ephemeral Secrets:** 4-digit PINs, Bearer session tokens, and download tickets are generated with `SecureRandom` and live **strictly in RAM** — never written to SharedPreferences, DataStore, SQLite, or logs.
- **Strict Allowlist Backup Rules:**
  - `res/xml/backup_rules.xml` (API 24–30): Strict allowlist containing only `datastore/fast_share_settings.preferences_pb` (non-sensitive UI preferences: device display name, language, theme, toggles). All databases (`fast_share_history.db` containing peer IPs and resume sessions), `ReceivedFiles/`, `ReceivedFiles/.partial/`, sharedprefs, and external files are excluded.
  - `res/xml/data_extraction_rules.xml` (API 31+): Identical strict allowlist for both `<cloud-backup disableIfNoEncryptionCapabilities="true">` and `<device-transfer>`.

### C. Web Authentication, Session & Download Ticket Security
- **PIN Verification:** Constant-time comparison (`MessageDigest.isEqual`) inside `WebAuthManager`, 5-attempt brute-force lockout (`60s` lockout returning `429 Too Many Requests` + `Retry-After`), and per-IP sliding-window rate limiting (`90 req / 60s`).
- **Session Tokens:** 256-bit cryptographically random hex tokens (`64` chars), bound to client IP, sliding 15-minute inactivity TTL with 60-minute absolute lifetime, stored in browser RAM only (never in `sessionStorage` or URL query parameters). Query-parameter PINs (`?pin=...`) are rejected with `401 Unauthorized`.
- **Session-Bound Download Tickets:** Short-lived (`60s`) 192-bit random opaque tickets bound to `(sessionToken, fileId, clientIp)`. Full downloads consume the ticket immediately; Range requests are capped at 8 hits per ticket; calling `POST /api/logout` immediately revokes all tickets issued by that session.
- **PIN Rotation & Shutdown:** Changing the PIN or stopping the server calls `invalidateAllSessions()`, revoking all tokens and download tickets immediately.

### D. Request Validation, HTTP Headers & DoS Resistance
- **Slowloris / Gate Exhaustion Mitigation:** TCP/HTTP sockets are tracked in `activeSockets` immediately on accept with a 10-second handshake timeout. TCP protocol header, JSON metadata, file size limits, rate limits, and PIN verification run before acquiring `incomingUploadGate`.
- **Strict Line Framing:** `readAsciiLineStrict` enforces exact line length caps and rejects oversized HTTP request lines with `414 URI Too Long` and oversized headers with `431 Request Header Fields Too Large`.
- **HTTP Security Headers:** All HTTP responses include `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`, and `Content-Security-Policy: default-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'`. No wildcard CORS (`Access-Control-Allow-Origin: *`) is emitted.

### E. File Name, Path Traversal & Storage Safety
- `NetworkUtils.sanitizeFileName` strips path separators, traversal sequences (`..`), null/control characters, and Windows/Android unsafe filename characters while preserving legitimate names and `+` signs.
- `NetworkUtils.ensureFileInsideDir` enforces canonical path confinement against directory traversal escapes.
- `NetworkUtils.uniqueDestinationFile` prevents accidental overwriting of existing completed files.
- `NetworkUtils.hasSufficientStorage` validates usable storage with safety margin before accepting transfers.
- Network security config (`network_security_config.xml`) allows cleartext only for RFC 1918 private LAN ranges (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) and `127.0.0.1`/`localhost`, denying cleartext to public internet domains.
