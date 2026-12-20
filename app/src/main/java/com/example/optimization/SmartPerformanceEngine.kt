package com.example.optimization

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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

    fun cachedCapabilities(): RealDeviceCapabilities = detector.snapshotCurrentCapabilitiesCached()

    fun createTransferSessionAdapter(): RealTimeTransferAdapter {
        val snap = refreshNow()
        return RealTimeTransferAdapter(
            detector = detector,
            baselinePlan = snap.plan,
            turboAllowed = turboEnabled,
            onPlanAdapted = { adaptedPlan ->
                _snapshot.update { current -> current.copy(plan = adaptedPlan) }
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
        val ramKnown = caps.totalRamBytes > 0L
        val ramGb = caps.totalRamBytes / (1024.0 * 1024.0 * 1024.0)
        val writeSpeed = caps.storageWriteMBps

        // Account for kernel-reserved RAM: 4 GB devices typically report ~3.5-3.8 GB, 8 GB report ~7.0-7.6 GB
        if (caps.isLowMemory || (ramKnown && ramGb < 3.2) || caps.cpuCores <= 4 || (writeSpeed != null && writeSpeed < 25.0)) {
            return DevicePerformanceTier.LOW_END
        }
        if ((!ramKnown || ramGb >= 6.8) && caps.cpuCores >= 8 && caps.is64Bit && (writeSpeed == null || writeSpeed >= 65.0)) {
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
            val chunk = if (turboMode) 256 * 1024 else 128 * 1024
            return AdaptiveOptimizationPlan(
                autoEnabled = false,
                tier = tier,
                chunkSizeBytes = chunk,
                socketBufferBytes = chunk * 2,
                maxConcurrentTransfers = 1,
                ioThreads = 1,
                diskFlushIntervalBytes = if (turboMode) 4 * 1024 * 1024 else 2 * 1024 * 1024,
                integrityMode = integrityMode,
                resumeSupported = true,
                throttleReason = SafetyThrottleReason.NONE
            )
        }

        // Base profile derived strictly from real detected device tier
        var chunkBytes = when (tier) {
            DevicePerformanceTier.LOW_END -> 128 * 1024
            DevicePerformanceTier.MID_RANGE -> 256 * 1024
            DevicePerformanceTier.HIGH_END -> 256 * 1024
        }
        var socketBufBytes = when (tier) {
            DevicePerformanceTier.LOW_END -> 256 * 1024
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
            DevicePerformanceTier.LOW_END -> 2 * 1024 * 1024
            DevicePerformanceTier.MID_RANGE -> 4 * 1024 * 1024
            DevicePerformanceTier.HIGH_END -> 8 * 1024 * 1024
        }

        // Only use Wi-Fi / Ethernet metrics to tune local transfers (never cellular downlink speeds on Hotspot)
        val isLocalLanMetric = caps.networkTypeLabel == "Wi-Fi" || caps.networkTypeLabel == "Ethernet"
        val effectiveLinkMbps = if (isLocalLanMetric) {
            caps.wifiLinkSpeedMbps ?: caps.downstreamBandwidthMbps
        } else {
            null
        }
        if (effectiveLinkMbps != null) {
            when {
                effectiveLinkMbps < 40 -> {
                    chunkBytes = chunkBytes.coerceAtMost(128 * 1024)
                    socketBufBytes = socketBufBytes.coerceAtMost(256 * 1024)
                    maxConcurrent = 1
                }
                effectiveLinkMbps >= 500 && tier == DevicePerformanceTier.HIGH_END && turboMode -> {
                    socketBufBytes = 1024 * 1024
                }
            }
        }

        // Storage I/O adaptation
        var throttleReason = SafetyThrottleReason.NONE
        val writeMBps = caps.storageWriteMBps
        if (writeMBps != null && writeMBps < 20.0) {
            chunkBytes = chunkBytes.coerceAtMost(128 * 1024)
            flushInterval = 2 * 1024 * 1024
            maxConcurrent = 1
            throttleReason = SafetyThrottleReason.SLOW_STORAGE
        }

        // Memory safety adaptation
        val availMb = caps.availableRamBytes / (1024L * 1024L)
        if (caps.isLowMemory || (availMb in 1..320)) {
            chunkBytes = chunkBytes.coerceAtMost(128 * 1024)
            socketBufBytes = socketBufBytes.coerceAtMost(256 * 1024)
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
}

/**
 * Monitors real-time transfer throughput, RAM pressure, storage write latency, and thermal state
 * during an active file transfer using cached telemetry so I/O loops never stall on Binder calls.
 */
class RealTimeTransferAdapter(
    private val detector: DeviceCapabilityDetector,
    private val baselinePlan: AdaptiveOptimizationPlan,
    private val turboAllowed: Boolean = true,
    private val onPlanAdapted: (AdaptiveOptimizationPlan) -> Unit
) {
    private var currentPlan: AdaptiveOptimizationPlan = baselinePlan
    private var lastAdaptTimeMs: Long = System.currentTimeMillis()
    private var previousWindowBps: Long = 0L
    private var lastWindowBytes: Long = 0L
    private var steppedUpChunk: Boolean = false
    private var consecutiveSlowWindows: Int = 0
    private var windowIoMsSum: Long = 0L
    private var windowChunkCount: Long = 0L
    private var stepUpCooldownUntilMs: Long = 0L

    val activeChunkSizeBytes: Int
        get() = currentPlan.chunkSizeBytes

    val activePlan: AdaptiveOptimizationPlan
        get() = currentPlan

    fun onChunkTransferred(totalBytesTransferred: Long, chunkIoMs: Long) {
        if (!baselinePlan.autoEnabled) return
        windowIoMsSum += chunkIoMs.coerceAtLeast(0L)
        windowChunkCount++

        val now = System.currentTimeMillis()
        val elapsedMs = now - lastAdaptTimeMs
        if (elapsedMs < 2_500L) return

        val avgChunkIoMs = if (windowChunkCount > 0L) windowIoMsSum / windowChunkCount else chunkIoMs
        windowIoMsSum = 0L
        windowChunkCount = 0L

        val deltaBytes = (totalBytesTransferred - lastWindowBytes).coerceAtLeast(0L)
        val windowBps = (deltaBytes * 1000L) / elapsedMs.coerceAtLeast(1L)
        lastAdaptTimeMs = now
        lastWindowBytes = totalBytesTransferred

        val liveCaps = detector.snapshotCurrentCapabilitiesCached(maxAgeMs = 4_000L)
        val availMb = liveCaps.availableRamBytes / (1024L * 1024L)
        val lowBattery = liveCaps.batteryPercent != null && liveCaps.batteryPercent <= 15 && !liveCaps.isCharging

        var nextChunk = currentPlan.chunkSizeBytes
        var nextReason = SafetyThrottleReason.NONE

        when {
            liveCaps.isThermallyThrottled -> {
                nextChunk = 64 * 1024
                nextReason = SafetyThrottleReason.HIGH_TEMPERATURE
                steppedUpChunk = false
                consecutiveSlowWindows = 0
                stepUpCooldownUntilMs = now + 10_000L
            }

            liveCaps.isLowMemory || (availMb in 1..280) -> {
                nextChunk = 64 * 1024
                nextReason = SafetyThrottleReason.LOW_RAM
                steppedUpChunk = false
                consecutiveSlowWindows = 0
                stepUpCooldownUntilMs = now + 10_000L
            }

            liveCaps.isPowerSaveMode || lowBattery -> {
                nextChunk = currentPlan.chunkSizeBytes.coerceAtMost(128 * 1024)
                nextReason = SafetyThrottleReason.BATTERY_SAVER
                steppedUpChunk = false
                consecutiveSlowWindows = 0
                stepUpCooldownUntilMs = now + 10_000L
            }

            avgChunkIoMs > 500L -> {
                consecutiveSlowWindows++
                if (consecutiveSlowWindows >= 2) {
                    nextChunk = (currentPlan.chunkSizeBytes / 2).coerceAtLeast(128 * 1024)
                    nextReason = SafetyThrottleReason.SLOW_STORAGE
                    steppedUpChunk = false
                    stepUpCooldownUntilMs = now + 10_000L
                }
            }

            steppedUpChunk && previousWindowBps > 0L && windowBps < (previousWindowBps * 0.65).toLong() -> {
                // Automatic rollback only when step-up causes a sustained throughput drop
                nextChunk = baselinePlan.chunkSizeBytes
                nextReason = SafetyThrottleReason.SPEED_ROLLBACK
                steppedUpChunk = false
                consecutiveSlowWindows = 0
                stepUpCooldownUntilMs = now + 15_000L
            }

            else -> {
                consecutiveSlowWindows = 0
                val maxAllowedChunk = if (turboAllowed) 512 * 1024 else 128 * 1024
                if (turboAllowed &&
                    now >= stepUpCooldownUntilMs &&
                    previousWindowBps > 0L &&
                    windowBps > (previousWindowBps * 1.15).toLong() &&
                    currentPlan.tier != DevicePerformanceTier.LOW_END &&
                    currentPlan.chunkSizeBytes < maxAllowedChunk
                ) {
                    nextChunk = (currentPlan.chunkSizeBytes * 2).coerceAtMost(maxAllowedChunk)
                    steppedUpChunk = true
                }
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
