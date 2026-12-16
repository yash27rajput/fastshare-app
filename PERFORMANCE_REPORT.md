# Fast Share — Performance Optimization Report (Low-End & Modern Android)

Fast Share is engineered to stream multi-gigabyte files reliably on both low-end Android 7/8 devices (1–2 GB RAM, eMMC storage) and modern flagship devices without sacrificing SHA-256 integrity or resume safety.

---

## 1. Memory & Streaming Architecture
- **Zero Whole-File RAM Buffering:** Both `LocalShareServer` (TCP receive, Web upload, Web download) and `LocalShareClient` (TCP send) stream strictly via fixed-size buffers (`BufferedInputStream` / `BufferedOutputStream` / `FileOutputStream`). Files of any size (MB, GB, TB) use constant heap memory.
- **Tier-Aware Buffer Allocation (New Optimization):**
  - Previously, transfer loops unconditionally allocated `512 KB` byte arrays even when `SmartPerformanceEngine` classified the phone as `LOW_END` (where active chunk size is capped at `64 KB`).
  - Now, `LocalShareClient` and `LocalShareServer` allocate `128 KB` buffer ceilings on `DevicePerformanceTier.LOW_END` devices and `512 KB` (or `256 KB` for Web download) on `MID_RANGE` / `HIGH_END` devices — cutting per-transfer heap spikes by up to 75% on memory-constrained phones without reducing throughput on fast phones.
- **Adaptive Chunking & Thermal/Battery Awareness:** `SmartPerformanceEngine` adapts chunk size (`64 KB` to `512 KB`), socket buffers, and disk flush intervals (`512 KB` to `2 MB`) using real RAM (`ActivityManager.MemoryInfo`), CPU core count, thermal status, power-save mode, and live I/O latency measurements.

## 2. Startup Storage Probe Optimization
- **Before:** `DeviceCapabilityDetector.measureRealStoragePerformance()` wrote and read a `2 MB` temporary file on startup using `128 KB` buffers regardless of remaining free storage.
- **After:** Reduced to a lightweight `512 KB` sequential probe using `64 KB` buffers and automatically skipped if usable cache space is below `64 MB`, reducing flash wear and startup I/O latency on older eMMC phones.

## 3. Thumbnail & UI Efficiency
- **No Heavy Image/HTTP Libraries:** Coil, OkHttp, Retrofit, Moshi, CameraX, ZXing, Firebase, and Material Icons Extended are excluded from the build. `ThumbnailCache` decodes thumbnails natively with `BitmapFactory.Options.inSampleSize` downsampling and a bounded in-memory LRU cache (`16 MB` max, 48 items) so selecting many photos never triggers `OutOfMemoryError`.
- **Throttled UI Progress Updates:** Network loops throttle `StateFlow` UI emissions to every `100–120 ms` (plus final completion), avoiding excessive Compose recompositions during high-speed transfers.

## 4. Database, Coroutine & Resource Lifecycle
- **Room Database:** `transfer_history` uses an indexed `transferKey` column for O(log n) deduplication and `Flow`-backed queries; stale resume records in `transfer_sessions` (>24h) are pruned on startup.
- **Socket & WakeLock Cleanup:** Every accepted TCP/HTTP socket is tracked in `activeSockets` and closed in `finally` / `stop()` / `cancelActiveTransfer()`. `TransferForegroundService` acquires a bounded `PARTIAL_WAKE_LOCK` only while a transfer is active and releases it immediately upon completion or destruction.
- **NSD MulticastLock:** Synchronized lifecycle guarantees `MulticastLock` is released on `stopDiscovery()`, `release()`, and every discovery failure/exception path, preventing Wi-Fi battery drain.
- **APK Footprint:** Cleaned Gradle dependencies and removed unused plugins (`google-services`, `secrets`, Firebase/CameraX/Coil/OkHttp/Retrofit/ZXing catalog entries); verified Debug APK size is `12 MB`, and Release R8 minification + resource shrinking (`isMinifyEnabled = true`, `isShrinkResources = true`, `isCrunchPngs = true`) compiles and optimizes cleanly.
