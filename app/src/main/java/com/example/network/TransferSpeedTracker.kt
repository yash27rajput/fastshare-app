package com.example.network

/**
 * Computes honest, sustained transfer throughput using a monotonic clock and a bounded
 * rolling sliding window (default 4 seconds).
 *
 * Why this exists:
 * - Measuring raw bytes / elapsed time in the first 200-500 ms severely over-reports speed
 *   because OS socket send buffers (SO_SNDBUF) accept megabytes instantly before packets
 *   leave the device.
 * - Taking max(instant, average) locks onto that initial burst and yields wildly inaccurate ETAs.
 *
 * This tracker suppresses speed/ETA during a short warm-up window, computes real sustained
 * throughput over recent seconds, responds promptly when transfers actually slow down, and
 * reports exact end-to-end average speed on completion.
 */
class TransferSpeedTracker(
    private val startBytes: Long = 0L,
    private val warmupMs: Long = DEFAULT_WARMUP_MS,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val minSampleIntervalMs: Long = DEFAULT_MIN_SAMPLE_INTERVAL_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    companion object {
        const val DEFAULT_SEND_WARMUP_MS = 800L
        const val DEFAULT_WARMUP_MS = 600L
        const val DEFAULT_WINDOW_MS = 4_000L
        const val DEFAULT_MIN_SAMPLE_INTERVAL_MS = 150L
        private const val MAX_SAMPLES = 40
    }

    private data class Sample(val timeMs: Long, val bytes: Long)

    private val startTimeMs: Long = clockMs()
    private val samples = ArrayDeque<Sample>(MAX_SAMPLES)
    private var smoothedSpeedBps: Long = 0L
    private var lastSampleTimeMs: Long = startTimeMs
    private var lastRecordedBytes: Long = startBytes

    init {
        samples.addLast(Sample(startTimeMs, startBytes))
    }

    /**
     * Records cumulative bytes transferred (including any initial resume offset [startBytes])
     * and returns the current smoothed sustained speed in bytes/sec (0L during warm-up).
     */
    fun update(currentTotalBytes: Long): Long {
        val now = clockMs()
        val safeBytes = currentTotalBytes.coerceAtLeast(lastRecordedBytes)
        lastRecordedBytes = safeBytes

        if (now - lastSampleTimeMs >= minSampleIntervalMs || samples.size == 1) {
            samples.addLast(Sample(now, safeBytes))
            lastSampleTimeMs = now
            while (samples.size > MAX_SAMPLES) {
                samples.removeFirst()
            }
        }

        // Trim samples strictly older than the rolling window while keeping at least 1 anchor point
        val cutoff = now - windowMs
        while (samples.size > 2 && samples.first().timeMs < cutoff) {
            samples.removeFirst()
        }

        val elapsedMs = (now - startTimeMs).coerceAtLeast(0L)
        if (elapsedMs < warmupMs) {
            return 0L
        }

        val anchor = samples.first()
        val windowElapsedMs = (now - anchor.timeMs).coerceAtLeast(1L)
        val windowBytes = (safeBytes - anchor.bytes).coerceAtLeast(0L)
        val windowSpeedBps = ((windowBytes * 1000.0) / windowElapsedMs.toDouble()).toLong()

        val totalSessionBytes = (safeBytes - startBytes).coerceAtLeast(0L)
        if (totalSessionBytes <= 0L) {
            smoothedSpeedBps = 0L
            return 0L
        }

        smoothedSpeedBps = when {
            smoothedSpeedBps <= 0L -> windowSpeedBps
            // Drop promptly on genuine slowdowns/stalls so ETA stays honest
            windowSpeedBps < (smoothedSpeedBps * 5L) / 10L ->
                ((smoothedSpeedBps * 35L + windowSpeedBps * 65L) / 100L).coerceAtLeast(0L)
            // Moderate smoothing on upward swings to avoid spiky ETA flicker
            else ->
                ((smoothedSpeedBps * 75L + windowSpeedBps * 25L) / 100L).coerceAtLeast(0L)
        }
        return smoothedSpeedBps
    }

    /**
     * Exact end-to-end average speed for this transfer session (bytes transferred in this session
     * divided by monotonic wall-clock duration). Call after socket flush / final receiver ACK.
     */
    fun finalAverageSpeed(finalTotalBytes: Long = lastRecordedBytes): Long {
        val elapsedMs = (clockMs() - startTimeMs).coerceAtLeast(1L)
        val sessionBytes = (finalTotalBytes - startBytes).coerceAtLeast(0L)
        if (sessionBytes <= 0L) return 0L
        return ((sessionBytes * 1000.0) / elapsedMs.toDouble()).toLong().coerceAtLeast(1L)
    }
}
