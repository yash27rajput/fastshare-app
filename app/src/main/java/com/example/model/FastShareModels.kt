package com.example.model

import android.net.Uri
import java.util.Locale

enum class AppLanguage(val code: String) {
    GUJARATI("gu"),
    ENGLISH("en")
}

enum class ThemeMode(val code: String) {
    SYSTEM("system"),
    DARK("dark"),
    LIGHT("light")
}

enum class ShareTab {
    RECEIVE,
    SEND,
    HISTORY
}

enum class TransferDirection {
    RECEIVED,
    SENT
}

enum class TransferStatus {
    DONE,
    FAILED,
    CANCELLED,
    PAUSED
}

enum class HistoryFilter {
    ALL,
    RECEIVED,
    SENT
}

data class UserSettings(
    val deviceName: String = "",
    val language: AppLanguage = AppLanguage.GUJARATI,
    val autoOptimization: Boolean = true,
    val turboMode: Boolean = true,
    val autoAccept: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val saveFolderUri: String? = null,
    val saveFolderDisplayPath: String? = null,
    val trustedDevices: Set<String> = emptySet(),
    val feedbackAlertsEnabled: Boolean = true
)

data class NearbyDevice(
    val id: String,
    val name: String,
    val ipAddress: String,
    val tcpPort: Int,
    val httpPort: Int = 8080,
    val protocolLabel: String = "NSD",
    val turboSupported: Boolean = true,
    val prefilledPin: String? = null,
    val deviceModel: String = ""
)

data class SelectedFileItem(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String
)

data class IncomingTransferRequest(
    val requestId: String,
    val senderName: String,
    val senderIp: String,
    val fileName: String,
    val sizeBytes: Long,
    val protocol: String,
    val batchTotal: Int = 1,
    val batchTotalBytes: Long = sizeBytes
)

data class ActiveTransferState(
    val fileName: String,
    val peerName: String,
    val direction: TransferDirection,
    val transferredBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val isTurbo: Boolean,
    val chunkSizeKb: Int = 256,
    val integrityLabel: String = "SHA-256",
    val isResuming: Boolean = false,
    val currentFileIndex: Int = 1,
    val totalFiles: Int = 1,
    val canPause: Boolean = false
) {
    val progress: Float
        get() = if (totalBytes > 0L) (transferredBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else 0f

    val remainingSeconds: Long?
        get() {
            if (speedBytesPerSec <= 0L || totalBytes <= 0L) return null
            val remainingBytes = (totalBytes - transferredBytes).coerceAtLeast(0L)
            if (remainingBytes == 0L) return 0L
            return ((remainingBytes + speedBytesPerSec - 1L) / speedBytesPerSec).coerceAtLeast(1L)
        }
}

data class PausedTransferState(
    val device: NearbyDevice,
    val remainingFiles: List<SelectedFileItem>,
    val currentFileName: String,
    val transferredBytes: Long,
    val totalBytes: Long,
    val pin: String,
    val completedCount: Int,
    val totalFiles: Int,
    val batchId: String = "",
    val isCustomBatch: Boolean = false
)

data class ReceivedTextMessage(
    val senderName: String,
    val senderIp: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class CompletedTransferFile(
    val fileName: String,
    val sizeBytes: Long,
    val status: TransferStatus,
    val localFilePath: String? = null,
    val sourceUri: String? = null,
    val mimeType: String = "application/octet-stream"
)

data class TransferCompleteSummary(
    val direction: TransferDirection,
    val peerName: String,
    val files: List<CompletedTransferFile>,
    val totalBytes: Long,
    val averageSpeedBytesPerSec: Long = 0L,
    val peerIp: String? = null,
    val targetDevice: NearbyDevice? = null
) {
    val succeededCount: Int
        get() = files.count { it.status == TransferStatus.DONE }

    val failedCount: Int
        get() = files.count { it.status != TransferStatus.DONE }
}

object FormatUtils {
    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        val tb = gb * 1024.0
        return when {
            bytes >= tb -> String.format(Locale.US, "%.2f TB", bytes / tb)
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        val kb = 1024.0
        val mb = kb * 1024.0
        return when {
            bytesPerSec >= mb -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / mb)
            else -> String.format(Locale.US, "%.0f KB/s", bytesPerSec / kb)
        }
    }

    fun formatSpeedPerMinute(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/min"
        val bytesPerMin = bytesPerSec.toDouble() * 60.0
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytesPerMin >= gb -> String.format(Locale.US, "%.2f GB/min", bytesPerMin / gb)
            bytesPerMin >= mb -> String.format(Locale.US, "%.1f MB/min", bytesPerMin / mb)
            else -> String.format(Locale.US, "%.0f KB/min", bytesPerMin / kb)
        }
    }

    fun formatEta(remainingSeconds: Long?, suffix: String = "left"): String {
        if (remainingSeconds == null) return ""
        if (remainingSeconds <= 0L) return "0s $suffix"
        val hours = remainingSeconds / 3600L
        val minutes = (remainingSeconds % 3600L) / 60L
        val seconds = remainingSeconds % 60L
        val duration = when {
            hours > 0L -> String.format(Locale.US, "%dh %02dm", hours, minutes)
            minutes > 0L -> String.format(Locale.US, "%dm %02ds", minutes, seconds)
            else -> "${seconds}s"
        }
        return "$duration $suffix"
    }
}
