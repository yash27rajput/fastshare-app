package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.ActiveTransferState
import com.example.model.FormatUtils
import com.example.model.TransferDirection
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground Service keeping active file transfers alive during background/screen-off operation.
 *
 * Resource & compatibility discipline:
 * - Declares foregroundServiceType="dataSync" for Android 14+ (API 34+).
 * - Creates a low-importance notification channel on Android 8+ (API 26+).
 * - Acquires a bounded PARTIAL_WAKE_LOCK strictly during an active transfer and releases it
 *   immediately when the transfer finishes, cancels, or the service stops/destroys.
 * - Handles Android 12+ background start restrictions gracefully without crashing.
 */
class TransferForegroundService : Service() {

    companion object {
        private const val TAG = "TransferFgService"
        const val CHANNEL_ID = "fast_share_transfer_channel"
        const val NOTIFICATION_ID = 4101

        const val ACTION_UPDATE_PROGRESS = "com.example.action.TRANSFER_UPDATE_PROGRESS"
        const val ACTION_STOP_TRANSFER = "com.example.action.TRANSFER_STOP"
        const val ACTION_CANCEL_REQUESTED = "com.example.action.TRANSFER_CANCEL_REQUESTED"

        const val EXTRA_FILE_NAME = "extra_file_name"
        const val EXTRA_PEER_NAME = "extra_peer_name"
        const val EXTRA_DIRECTION = "extra_direction"
        const val EXTRA_TRANSFERRED_BYTES = "extra_transferred_bytes"
        const val EXTRA_TOTAL_BYTES = "extra_total_bytes"
        const val EXTRA_SPEED_BPS = "extra_speed_bps"

        private const val WAKELOCK_TAG = "FastShare:TransferWakeLock"
        private const val WAKELOCK_TIMEOUT_MS = 10 * 60_000L

        private val cancelHandlerRef = AtomicReference<(() -> Unit)?>(null)
        private val shouldRun = java.util.concurrent.atomic.AtomicBoolean(false)

        @Volatile
        private var isServiceRunning: Boolean = false

        fun setCancelCallback(callback: (() -> Unit)?) {
            cancelHandlerRef.set(callback)
        }

        fun startOrUpdate(context: Context, state: ActiveTransferState) {
            shouldRun.set(true)
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, TransferForegroundService::class.java).apply {
                action = ACTION_UPDATE_PROGRESS
                putExtra(EXTRA_FILE_NAME, state.fileName)
                putExtra(EXTRA_PEER_NAME, state.peerName)
                putExtra(EXTRA_DIRECTION, state.direction.name)
                putExtra(EXTRA_TRANSFERRED_BYTES, state.transferredBytes)
                putExtra(EXTRA_TOTAL_BYTES, state.totalBytes)
                putExtra(EXTRA_SPEED_BPS, state.speedBytesPerSec)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isServiceRunning) {
                    ContextCompat.startForegroundService(appCtx, intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to start/update transfer foreground service: ${e.javaClass.simpleName}")
            }
        }

        fun stop(context: Context) {
            shouldRun.set(false)
            if (!isServiceRunning) return
            val appCtx = context.applicationContext
            try {
                val intent = Intent(appCtx, TransferForegroundService::class.java).apply {
                    action = ACTION_STOP_TRANSFER
                }
                appCtx.startService(intent)
            } catch (_: Exception) {
                try {
                    appCtx.stopService(Intent(appCtx, TransferForegroundService::class.java))
                } catch (_: Exception) {
                }
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var notificationManager: NotificationManager? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_TRANSFER -> {
                stopAndRelease()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_REQUESTED -> {
                shouldRun.set(false)
                cancelHandlerRef.get()?.invoke()
                stopAndRelease()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_PROGRESS -> {
                val fileName = intent.getStringExtra(EXTRA_FILE_NAME).orEmpty().ifBlank { "File" }
                val peerName = intent.getStringExtra(EXTRA_PEER_NAME).orEmpty().ifBlank { "Peer" }
                val directionName = intent.getStringExtra(EXTRA_DIRECTION) ?: TransferDirection.RECEIVED.name
                val transferred = intent.getLongExtra(EXTRA_TRANSFERRED_BYTES, 0L).coerceAtLeast(0L)
                val total = intent.getLongExtra(EXTRA_TOTAL_BYTES, 0L).coerceAtLeast(0L)
                val speed = intent.getLongExtra(EXTRA_SPEED_BPS, 0L).coerceAtLeast(0L)

                val notification = buildNotification(
                    fileName = fileName,
                    peerName = peerName,
                    isSending = directionName == TransferDirection.SENT.name,
                    transferredBytes = transferred,
                    totalBytes = total,
                    speedBytesPerSec = speed
                )

                try {
                    if (!isServiceRunning) {
                        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        } else {
                            0
                        }
                        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
                        isServiceRunning = true
                    } else {
                        notificationManager?.notify(NOTIFICATION_ID, notification)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed posting foreground transfer notification: ${e.javaClass.simpleName}")
                }

                // If transfer finished before onStartCommand ran (fast small-file race), stop cleanly now
                if (!shouldRun.get()) {
                    stopAndRelease()
                    return START_NOT_STICKY
                }
                acquireOrRefreshWakeLock()
            }
            else -> {
                if (!isServiceRunning) {
                    stopSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ (API 35+) dataSync FGS timeout safeguard to prevent system crash
        shouldRun.set(false)
        stopAndRelease()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Release wakelock if process task is swiped away without an active transfer
        if (!isServiceRunning) {
            releaseWakeLock()
        }
    }

    override fun onDestroy() {
        isServiceRunning = false
        releaseWakeLock()
        super.onDestroy()
    }

    private fun stopAndRelease() {
        isServiceRunning = false
        releaseWakeLock()
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "File Transfers",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows progress for active Fast Share file transfers"
                setShowBadge(false)
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        fileName: String,
        peerName: String,
        isSending: Boolean,
        transferredBytes: Long,
        totalBytes: Long,
        speedBytesPerSec: Long
    ): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val immutableFlag = PendingIntent.FLAG_IMMUTABLE
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag
        )

        val cancelIntent = Intent(this, TransferForegroundService::class.java).apply {
            action = ACTION_CANCEL_REQUESTED
        }
        val cancelPendingIntent = PendingIntent.getService(
            this,
            1,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag
        )

        val percent = if (totalBytes > 0L) {
            ((transferredBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            0
        }
        val titlePrefix = if (isSending) "Sending" else "Receiving"
        val details = buildString {
            append(peerName)
            if (totalBytes > 0L) {
                append(" • ")
                append(percent)
                append("%")
            }
            if (speedBytesPerSec > 0L) {
                append(" • ")
                append(FormatUtils.formatSpeed(speedBytesPerSec))
                val remainingBytes = (totalBytes - transferredBytes).coerceAtLeast(0L)
                if (totalBytes > 0L && remainingBytes > 0L) {
                    val etaSec = ((remainingBytes + speedBytesPerSec - 1L) / speedBytesPerSec).coerceAtLeast(1L)
                    append(" • ")
                    append(FormatUtils.formatEta(etaSec, "left"))
                }
            }
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_fast_share)
            .setContentTitle("$titlePrefix $fileName")
            .setContentText(details)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, percent, totalBytes <= 0L)
            .setContentIntent(contentPendingIntent)
            .addAction(0, "Cancel", cancelPendingIntent)
            .build()
    }

    private fun acquireOrRefreshWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire WakeLock: ${e.javaClass.simpleName}")
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
    }
}
