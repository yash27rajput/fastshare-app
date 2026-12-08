package com.example.optimization

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class DevicePerformanceTier {
    LOW_END,
    MID_RANGE,
    HIGH_END
}

enum class SafetyThrottleReason {
    NONE,
    LOW_RAM,
    HIGH_TEMPERATURE,
    BATTERY_SAVER,
    SLOW_STORAGE,
    SPEED_ROLLBACK
}

data class AdaptiveOptimizationPlan(
    val autoEnabled: Boolean = true,
    val tier: DevicePerformanceTier = DevicePerformanceTier.MID_RANGE,
    val chunkSizeBytes: Int = 256 * 1024,
    val socketBufferBytes: Int = 512 * 1024,
    val maxConcurrentTransfers: Int = 2,
    val ioThreads: Int = 2,
    val diskFlushIntervalBytes: Int = 2 * 1024 * 1024,
    val integrityMode: String = "SHA-256",
    val resumeSupported: Boolean = true,
    val throttleReason: SafetyThrottleReason = SafetyThrottleReason.NONE
) {
    val chunkSizeKb: Int get() = chunkSizeBytes / 1024
    val socketBufferKb: Int get() = socketBufferBytes / 1024
}

data class OptimizationSnapshot(
    val capabilities: RealDeviceCapabilities,
    val plan: AdaptiveOptimizationPlan
)

class SmartPerformanceEngine(
    private val detector: DeviceCapabilityDetector
) {
    private val _snapshot = MutableStateFlow(
        buildSnapshot(detector.snapshotCurrentCapabilities(), autoOptimization = true, turboMode = true)
    )
    val snapshot: StateFlow<OptimizationSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var autoEnabled: Boolean = true

    @Volatile
    private var turboEnabled: Boolean = true

    suspend fun initialize(autoOptimization: Boolean, turboMode: Boolean) {
        autoEnabled = autoOptimization
        turboEnabled = turboMode
        val caps = detector.detectCapabilities(runStorageBenchmark = true)
        _snapshot.value = buildSnapshot(caps, autoOptimization, turboMode)
    }

    fun refreshNow(autoOptimization: Boolean = autoEnabled, turboMode: Boolean = turboEnabled): OptimizationSnapshot {
        autoEnabled = autoOptimization
        turboEnabled = turboMode
        val caps = detector.snapshotCurrentCapabilities()
        val updated = buildSnapshot(caps, autoOptimization, turboMode)
        _snapshot.value = updated
        return updated
    }

    fun currentPlan(): AdaptiveOptimizationPlan = _snapshot.value.plan

    fun createTransferSessionAdapter(): RealTimeTransferAdapter {
        val snap = refreshNow()
        return RealTimeTransferAdapter(
            detector = detector,
            baselinePlan = snap.plan,
            onPlanAdapted = { adaptedPlan ->
                _snapshot.value = _snapshot.value.copy(plan = adaptedPlan)
            }
        )
    }

    private fun buildSnapshot(
        caps: RealDeviceCapabilities,
        autoOptimization: Boolean,
        turboMode: Boolean
    ): OptimizationSnapshot {
        val tier = classifyDeviceTier(caps)
        val plan = computeOptimalPlan(caps, tier, autoOptimization, turboMode)
        return OptimizationSnapshot(capabilities = caps, plan = plan)
    }

    private fun classifyDeviceTier(caps: RealDeviceCapabilities): DevicePerformanceTier {
        val ramGb = caps.totalRamBytes / (1024.0 * 1024.0 * 1024.0)
        val writeSpeed = caps.storageWriteMBps

        if (caps.isLowMemory || ramGb < 3.6 || caps.cpuCores <= 4 || (writeSpeed != null && writeSpeed < 35.0)) {
            return DevicePerformanceTier.LOW_END
        }
        if (ramGb >= 7.2 && caps.cpuCores >= 8 && caps.is64Bit && (writeSpeed == null || writeSpeed >= 80.0)) {
            return DevicePerformanceTier.HIGH_END
        }
        return DevicePerformanceTier.MID_RANGE
    }

    private fun computeOptimalPlan(
        caps: RealDeviceCapabilities,
        tier: DevicePerformanceTier,
        autoOptimization: Boolean,
        turboMode: Boolean
    ): AdaptiveOptimizationPlan {
        val integrityMode = if (caps.is64Bit && caps.sdkInt >= 26) {
            "SHA-256 HW"
        } else {
            "SHA-256"
        }

        if (!autoOptimization) {
            val chunk = if (turboMode) 256 * 1024 else 64 * 1024
            return AdaptiveOptimizationPlan(
                autoEnabled = false,
                tier = tier,
                chunkSizeBytes = chunk,
                socketBufferBytes = chunk * 2,
                maxConcurrentTransfers = 1,
                ioThreads = 1,
                diskFlushIntervalBytes = 1024 * 1024,
                integrityMode = integrityMode,
                resumeSupported = true,
                throttleReason = SafetyThrottleReason.NONE
            )
        }

        // Base profile derived strictly from real detected device tier
        var chunkBytes = when (tier) {
            DevicePerformanceTier.LOW_END -> 64 * 1024
            DevicePerformanceTier.MID_RANGE -> 256 * 1024
            DevicePerformanceTier.HIGH_END -> 512 * 1024
        }
        var socketBufBytes = when (tier) {
            DevicePerformanceTier.LOW_END -> 128 * 1024
            DevicePerformanceTier.MID_RANGE -> 512 * 1024
            DevicePerformanceTier.HIGH_END -> 1024 * 1024
        }
        var maxConcurrent = when (tier) {
            DevicePerformanceTier.LOW_END -> 1
            DevicePerformanceTier.MID_RANGE -> 2
            DevicePerformanceTier.HIGH_END -> 3
        }
        var ioThreads = when (tier) {
            DevicePerformanceTier.LOW_END -> 1
            DevicePerformanceTier.MID_RANGE -> 2
            DevicePerformanceTier.HIGH_END -> 3
        }
        var flushInterval = when (tier) {
            DevicePerformanceTier.LOW_END -> 512 * 1024
            DevicePerformanceTier.MID_RANGE -> 2 * 1024 * 1024
            DevicePerformanceTier.HIGH_END -> 4 * 1024 * 1024
        }

        // Network capacity adaptation using real Wi-Fi link speed / bandwidth
        val effectiveLinkMbps = caps.wifiLinkSpeedMbps ?: caps.downstreamBandwidthMbps
        if (effectiveLinkMbps != null) {
            when {
                effectiveLinkMbps < 60 -> {
                    chunkBytes = chunkBytes.coerceAtMost(64 * 1024)
                    socketBufBytes = socketBufBytes.coerceAtMost(128 * 1024)
                    maxConcurrent = 1
                }
                effectiveLinkMbps < 200 -> {
                    chunkBytes = chunkBytes.coerceAtMost(128 * 1024)
                    socketBufBytes = socketBufBytes.coerceAtMost(256 * 1024)
                }
                effectiveLinkMbps >= 500 && tier == DevicePerformanceTier.HIGH_END && turboMode -> {
                    socketBufBytes = 1024 * 1024
                }
            }
        }

        // Storage I/O adaptation
        var throttleReason = SafetyThrottleReason.NONE
        val writeMBps = caps.storageWriteMBps
        if (writeMBps != null && writeMBps < 30.0) {
            chunkBytes = chunkBytes.coerceAtMost(64 * 1024)
            flushInterval = 512 * 1024
            maxConcurrent = 1
            throttleReason = SafetyThrottleReason.SLOW_STORAGE
        }

        // Memory safety adaptation
        val availMb = caps.availableRamBytes / (1024L * 1024L)
        if (caps.isLowMemory || (availMb in 1..400)) {
            chunkBytes = chunkBytes.coerceAtMost(64 * 1024)
            socketBufBytes = socketBufBytes.coerceAtMost(128 * 1024)
            maxConcurrent = 1
            ioThreads = 1
            throttleReason = SafetyThrottleReason.LOW_RAM
        }

        // Battery & thermal safety adaptation
        val lowBattery = caps.batteryPercent != null && caps.batteryPercent <= 15 && !caps.isCharging
        if (caps.isPowerSaveMode || lowBattery) {
            chunkBytes = chunkBytes.coerceAtMost(128 * 1024)
            maxConcurrent = 1
            ioThreads = 1
            throttleReason = SafetyThrottleReason.BATTERY_SAVER
        }

        if (caps.isThermallyThrottled) {
            chunkBytes = chunkBytes.coerceAtMost(64 * 1024)
            socketBufBytes = socketBufBytes.coerceAtMost(128 * 1024)
            maxConcurrent = 1
            ioThreads = 1
            throttleReason = SafetyThrottleReason.HIGH_TEMPERATURE
        }

        if (!turboMode) {
            chunkBytes = chunkBytes.coerceAtMost(128 * 1024)
            socketBufBytes = socketBufBytes.coerceAtMost(256 * 1024)
            maxConcurrent = 1
        }

        return AdaptiveOptimizationPlan(
            autoEnabled = true,
            tier = tier,
            chunkSizeBytes = chunkBytes,
            socketBufferBytes = socketBufBytes,
            maxConcurrentTransfers = maxConcurrent,
            ioThreads = ioThreads,
            diskFlushIntervalBytes = flushInterval,
            integrityMode = integrityMode,
            resumeSupported = true,
            throttleReason = throttleReason
        )
    }

    companion object {
        fun formatRamGb(bytes: Long): String {
            if (bytes <= 0L) return "--"
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f GB", gb)
        }

        fun formatMBps(mbps: Double?): String {
            if (mbps == null || mbps <= 0.0) return "--"
            return String.format(Locale.US, "%.0f MB/s", mbps)
        }
    }
}

/**
 * Monitors real-time transfer throughput, RAM pressure, storage write latency, and thermal state
 * during an active file transfer. Automatically scales chunk sizes and rolls back to the proven
 * baseline if an optimization step reduces real throughput.
 */
class RealTimeTransferAdapter(
    private val detector: DeviceCapabilityDetector,
    private val baselinePlan: AdaptiveOptimizationPlan,
    private val onPlanAdapted: (AdaptiveOptimizationPlan) -> Unit
) {
    private var currentPlan: AdaptiveOptimizationPlan = baselinePlan
    private var lastAdaptTimeMs: Long = System.currentTimeMillis()
    private var previousWindowBps: Long = 0L
    private var lastWindowBytes: Long = 0L
    private var steppedUpChunk: Boolean = false

    val activeChunkSizeBytes: Int
        get() = currentPlan.chunkSizeBytes

    val activePlan: AdaptiveOptimizationPlan
        get() = currentPlan

    fun onChunkTransferred(totalBytesTransferred: Long, chunkIoMs: Long) {
        if (!baselinePlan.autoEnabled) return
        val now = System.currentTimeMillis()
        val elapsedMs = now - lastAdaptTimeMs
        if (elapsedMs < 600L) return

        val deltaBytes = (totalBytesTransferred - lastWindowBytes).coerceAtLeast(0L)
        val windowBps = (deltaBytes * 1000L) / elapsedMs.coerceAtLeast(1L)
        lastAdaptTimeMs = now
        lastWindowBytes = totalBytesTransferred

        val liveCaps = detector.snapshotCurrentCapabilities()
        val availMb = liveCaps.availableRamBytes / (1024L * 1024L)

        var nextChunk = currentPlan.chunkSizeBytes
        var nextReason = SafetyThrottleReason.NONE

        when {
            liveCaps.isThermallyThrottled -> {
                nextChunk = 64 * 1024
                nextReason = SafetyThrottleReason.HIGH_TEMPERATURE
                steppedUpChunk = false
            }

            liveCaps.isLowMemory || (availMb in 1..320) -> {
                nextChunk = 64 * 1024
                nextReason = SafetyThrottleReason.LOW_RAM
                steppedUpChunk = false
            }

            liveCaps.isPowerSaveMode -> {
                nextChunk = currentPlan.chunkSizeBytes.coerceAtMost(128 * 1024)
                nextReason = SafetyThrottleReason.BATTERY_SAVER
                steppedUpChunk = false
            }

            chunkIoMs > 120L -> {
                // Slow disk or congested network cycle: trim chunk size for smooth latency
                nextChunk = (currentPlan.chunkSizeBytes / 2).coerceAtLeast(64 * 1024)
                nextReason = SafetyThrottleReason.SLOW_STORAGE
                steppedUpChunk = false
            }

            steppedUpChunk && previousWindowBps > 0L && windowBps < (previousWindowBps * 0.80).toLong() -> {
                // Automatic rollback: speed dropped after step-up, revert safely to baseline
                nextChunk = baselinePlan.chunkSizeBytes
                nextReason = SafetyThrottleReason.SPEED_ROLLBACK
                steppedUpChunk = false
            }

            previousWindowBps > 0L && windowBps > (previousWindowBps * 1.10).toLong() &&
                currentPlan.tier != DevicePerformanceTier.LOW_END &&
                currentPlan.chunkSizeBytes < 512 * 1024 -> {
                // Healthy link & headroom: cautiously probe higher chunk size
                nextChunk = (currentPlan.chunkSizeBytes * 2).coerceAtMost(512 * 1024)
                steppedUpChunk = true
            }
        }

        previousWindowBps = windowBps

        if (nextChunk != currentPlan.chunkSizeBytes || nextReason != currentPlan.throttleReason) {
            currentPlan = currentPlan.copy(
                chunkSizeBytes = nextChunk,
                throttleReason = nextReason
            )
            onPlanAdapted(currentPlan)
        }
    }
}
