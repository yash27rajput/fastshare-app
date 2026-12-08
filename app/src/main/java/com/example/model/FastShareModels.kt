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
    CANCELLED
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
    val saveFolderDisplayPath: String? = null
)

data class NearbyDevice(
    val id: String,
    val name: String,
    val ipAddress: String,
    val tcpPort: Int,
    val httpPort: Int = 8080,
    val protocolLabel: String = "NSD",
    val turboSupported: Boolean = true,
    val prefilledPin: String? = null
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
    val protocol: String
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
    val isResuming: Boolean = false
) {
    val progress: Float
        get() = if (totalBytes > 0L) (transferredBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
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
}
