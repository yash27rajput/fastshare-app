package com.example.optimization

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.example.network.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

data class RealDeviceCapabilities(
    val processorLabel: String,
    val cpuCores: Int,
    val primaryAbi: String,
    val is64Bit: Boolean,
    val maxCpuFreqMhz: Int?,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val isLowMemory: Boolean,
    val androidVersionLabel: String,
    val sdkInt: Int,
    val storageWriteMBps: Double?,
    val storageReadMBps: Double?,
    val networkTypeLabel: String,
    val wifiLinkSpeedMbps: Int?,
    val wifiBandLabel: String?,
    val downstreamBandwidthMbps: Int?,
    val batteryPercent: Int?,
    val isCharging: Boolean,
    val batteryTempCelsius: Float?,
    val isPowerSaveMode: Boolean,
    val thermalStatusLabel: String,
    val isThermallyThrottled: Boolean
)

class DeviceCapabilityDetector(context: Context) {

    private val appContext = context.applicationContext
    private val activityManager =
        appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val powerManager =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private data class CachedSnapshot(
        val capabilities: RealDeviceCapabilities,
        val capturedAtMs: Long
    )

    private val benchmarkMutex = Mutex()

    @Volatile
    private var cachedStorageWriteMBps: Double? = null

    @Volatile
    private var cachedStorageReadMBps: Double? = null

    @Volatile
    private var cachedSnapshotHolder: CachedSnapshot? = null

    private val cachedCpuCores: Int by lazy {
        Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    }
    private val cachedPrimaryAbi: String by lazy {
        Build.SUPPORTED_ABIS.orEmpty().firstOrNull().orEmpty().ifBlank { "unknown" }
    }
    private val cachedIs64Bit: Boolean by lazy {
        Build.SUPPORTED_64_BIT_ABIS?.isNotEmpty() == true
    }
    private val cachedProcessorLabel: String by lazy { readRealProcessorName() }
    private val cachedMaxFreqMhz: Int? by lazy { readMaxCpuFreqMhz() }

    suspend fun detectCapabilities(runStorageBenchmark: Boolean = false): RealDeviceCapabilities =
        withContext(Dispatchers.IO) {
            if (runStorageBenchmark || cachedStorageWriteMBps == null) {
                benchmarkMutex.withLock {
                    if (runStorageBenchmark || cachedStorageWriteMBps == null) {
                        measureRealStoragePerformance()
                    }
                }
            }
            snapshotCurrentCapabilities()
        }

    fun snapshotCurrentCapabilitiesCached(maxAgeMs: Long = 4_000L): RealDeviceCapabilities {
        val now = System.currentTimeMillis()
        val holder = cachedSnapshotHolder
        if (holder != null && now - holder.capturedAtMs < maxAgeMs) {
            return holder.capabilities
        }
        return snapshotCurrentCapabilities()
    }

    fun snapshotCurrentCapabilities(): RealDeviceCapabilities {
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)

        val (networkType, downstreamMbps, wifiLinkMbps, wifiBand) = readRealNetworkMetrics()
        val (batteryPct, isCharging, batteryTempC) = readRealBatteryMetrics()
        val isPowerSave = powerManager?.isPowerSaveMode == true
        val (thermalLabel, isThermallyThrottled) = readRealThermalStatus(batteryTempC)

        val snapshot = RealDeviceCapabilities(
            processorLabel = cachedProcessorLabel,
            cpuCores = cachedCpuCores,
            primaryAbi = cachedPrimaryAbi,
            is64Bit = cachedIs64Bit,
            maxCpuFreqMhz = cachedMaxFreqMhz,
            totalRamBytes = memInfo.totalMem.coerceAtLeast(0L),
            availableRamBytes = memInfo.availMem.coerceAtLeast(0L),
            isLowMemory = memInfo.lowMemory,
            androidVersionLabel = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            sdkInt = Build.VERSION.SDK_INT,
            storageWriteMBps = cachedStorageWriteMBps,
            storageReadMBps = cachedStorageReadMBps,
            networkTypeLabel = networkType,
            wifiLinkSpeedMbps = wifiLinkMbps,
            wifiBandLabel = wifiBand,
            downstreamBandwidthMbps = downstreamMbps,
            batteryPercent = batteryPct,
            isCharging = isCharging,
            batteryTempCelsius = batteryTempC,
            isPowerSaveMode = isPowerSave,
            thermalStatusLabel = thermalLabel,
            isThermallyThrottled = isThermallyThrottled
        )
        cachedSnapshotHolder = CachedSnapshot(snapshot, System.currentTimeMillis())
        return snapshot
    }

    private fun measureRealStoragePerformance() {
        val cacheDir = appContext.cacheDir
        val usable = cacheDir.usableSpace
        // Skip benchmark when storage is unknown/unavailable (<= 0) or severely constrained (< 64 MB)
        if (usable <= 0L || usable < (64L * 1024L * 1024L)) {
            return
        }
        val benchFile = File(cacheDir, ".fastshare_io_bench_${UUID.randomUUID().toString().take(8)}.tmp")
        val totalBytes = 512 * 1024 // Lightweight 512 KB sequential I/O probe
        val block = ByteArray(64 * 1024) { idx -> (idx and 0xFF).toByte() }
        try {
            val writeStartNs = System.nanoTime()
            FileOutputStream(benchFile).use { fos ->
                var written = 0
                while (written < totalBytes) {
                    fos.write(block)
                    written += block.size
                }
                fos.flush()
            }
            val writeElapsedSec = ((System.nanoTime() - writeStartNs).coerceAtLeast(1L)) / 1_000_000_000.0
            val rawWriteMBps = (totalBytes / (1024.0 * 1024.0)) / writeElapsedSec
            // Avoid caching suspiciously tiny probe glitches or unbounded RAM-buffered spikes
            if (rawWriteMBps in 1.0..4_000.0) {
                cachedStorageWriteMBps = rawWriteMBps
            }

            val readBuf = ByteArray(64 * 1024)
            val readStartNs = System.nanoTime()
            var totalRead = 0L
            FileInputStream(benchFile).use { fis ->
                while (true) {
                    val count = fis.read(readBuf)
                    if (count <= 0) break
                    totalRead += count
                }
            }
            val readElapsedSec = ((System.nanoTime() - readStartNs).coerceAtLeast(1L)) / 1_000_000_000.0
            if (totalRead > 0L) {
                val rawReadMBps = (totalRead / (1024.0 * 1024.0)) / readElapsedSec
                // Note: 512 KB read often hits page cache; cap unrealistic outlier values
                cachedStorageReadMBps = rawReadMBps.coerceAtMost(2_500.0)
            }
        } catch (_: Exception) {
            // Keep null if storage is unavailable
        } finally {
            benchFile.delete()
        }
    }

    private fun readRealProcessorName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val soc = Build.SOC_MODEL.trim()
            val manuf = Build.SOC_MANUFACTURER.trim()
            if (soc.isNotBlank() && !soc.equals("unknown", ignoreCase = true)) {
                return if (manuf.isNotBlank() && !manuf.equals("unknown", ignoreCase = true) &&
                    !soc.lowercase(Locale.US).startsWith(manuf.lowercase(Locale.US))
                ) {
                    "$manuf $soc"
                } else {
                    soc
                }
            }
        }
        try {
            val cpuInfo = File("/proc/cpuinfo")
            if (cpuInfo.canRead()) {
                cpuInfo.useLines { lines ->
                    val hardwareLine = lines.firstOrNull {
                        it.startsWith("Hardware", ignoreCase = true) ||
                            it.startsWith("model name", ignoreCase = true)
                    }
                    val parsed = hardwareLine?.substringAfter(':')?.trim()
                    if (!parsed.isNullOrBlank()) return parsed.take(36)
                }
            }
        } catch (_: Exception) {
        }
        return Build.HARDWARE?.takeIf { it.isNotBlank() } ?: Build.BOARD.orEmpty().ifBlank { "ARM CPU" }
    }

    private fun readMaxCpuFreqMhz(): Int? {
        return try {
            var maxKhz = 0L
            val coresToCheck = cachedCpuCores.coerceIn(1, 16)
            for (core in 0 until coresToCheck) {
                val freqFile = File("/sys/devices/system/cpu/cpu$core/cpufreq/cpuinfo_max_freq")
                if (!freqFile.canRead()) continue
                val khz = runCatching { freqFile.readText().trim().toLongOrNull() }.getOrNull() ?: continue
                if (khz > maxKhz) maxKhz = khz
            }
            if (maxKhz > 0L) (maxKhz / 1000L).toInt() else null
        } catch (_: Exception) {
            null
        }
    }

    private data class NetworkMetrics(
        val typeLabel: String,
        val downstreamMbps: Int?,
        val wifiLinkMbps: Int?,
        val wifiBand: String?
    )

    @Suppress("DEPRECATION")
    private fun readRealNetworkMetrics(): NetworkMetrics {
        val hotspotActive = NetworkUtils.isHotspotActive(appContext)
        val cm = connectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps == null) {
            return NetworkMetrics(if (hotspotActive) "Hotspot" else "Offline", null, null, null)
        }

        val downstreamKbps = caps.linkDownstreamBandwidthKbps
        val downstreamMbps = if (downstreamKbps > 0) (downstreamKbps / 1000).coerceAtLeast(1) else null

        val typeLabel = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> if (hotspotActive) "Wi-Fi + Hotspot" else "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            hotspotActive -> "Hotspot"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            else -> "Network"
        }

        var wifiLinkMbps: Int? = null
        var wifiBand: String? = null
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            try {
                val info: WifiInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (caps.transportInfo as? WifiInfo) ?: wifiManager?.connectionInfo
                } else {
                    wifiManager?.connectionInfo
                }
                if (info != null) {
                    val speed = info.linkSpeed
                    if (speed > 0) wifiLinkMbps = speed
                    val freq = info.frequency
                    wifiBand = when {
                        freq in 2400..2500 -> "2.4 GHz"
                        freq in 4900..5900 -> "5 GHz"
                        freq >= 5925 -> "6 GHz"
                        else -> null
                    }
                }
            } catch (_: Exception) {
            }
        }

        return NetworkMetrics(
            typeLabel = typeLabel,
            downstreamMbps = downstreamMbps,
            wifiLinkMbps = wifiLinkMbps,
            wifiBand = wifiBand
        )
    }

    private data class BatteryMetrics(
        val percent: Int?,
        val isCharging: Boolean,
        val tempCelsius: Float?
    )

    private fun readRealBatteryMetrics(): BatteryMetrics {
        return try {
            val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return BatteryMetrics(null, false, null)
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val percent = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else null
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val rawTemp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            val tempC = if (rawTemp != Int.MIN_VALUE && rawTemp > 0) rawTemp / 10f else null
            BatteryMetrics(percent, isCharging, tempC)
        } catch (_: Exception) {
            BatteryMetrics(null, false, null)
        }
    }

    private fun readRealThermalStatus(batteryTempC: Float?): Pair<String, Boolean> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val status = try {
                powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
            } catch (_: Exception) {
                PowerManager.THERMAL_STATUS_NONE
            }
            return when (status) {
                PowerManager.THERMAL_STATUS_NONE -> "Normal" to (batteryTempC != null && batteryTempC >= 42f)
                PowerManager.THERMAL_STATUS_LIGHT -> "Warm" to (batteryTempC != null && batteryTempC >= 42f)
                PowerManager.THERMAL_STATUS_MODERATE -> "Moderate" to true
                PowerManager.THERMAL_STATUS_SEVERE -> "Severe" to true
                PowerManager.THERMAL_STATUS_CRITICAL,
                PowerManager.THERMAL_STATUS_EMERGENCY,
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "Critical" to true
                else -> "Normal" to false
            }
        }
        val warm = batteryTempC != null && batteryTempC >= 42f
        return (if (warm) "Warm" else "Normal") to warm
    }
}
