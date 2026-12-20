package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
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
import com.example.model.TransferCompleteSummary
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.network.AndroidPermissionHelper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground Service & Notification helper keeping active file transfers alive during
 * background/screen-off operation and posting completion alerts to the Android notification bar.
 */
class TransferForegroundService : Service() {

    companion object {
        private const val TAG = "TransferFgService"
        const val CHANNEL_ID = "fast_share_transfer_channel"
        const val COMPLETE_CHANNEL_ID = "fast_share_complete_channel"
        const val NOTIFICATION_ID = 4101
        private const val COMPLETE_NOTIFICATION_ID_BASE = 4102

        const val ACTION_UPDATE_PROGRESS = "com.example.action.TRANSFER_UPDATE_PROGRESS"
        const val ACTION_STOP_TRANSFER = "com.example.action.TRANSFER_STOP"
        const val ACTION_CANCEL_REQUESTED = "com.example.action.TRANSFER_CANCEL_REQUESTED"

        const val EXTRA_FILE_NAME = "extra_file_name"
        const val EXTRA_PEER_NAME = "extra_peer_name"
        const val EXTRA_DIRECTION = "extra_direction"
        const val EXTRA_TRANSFERRED_BYTES = "extra_transferred_bytes"
        const val EXTRA_TOTAL_BYTES = "extra_total_bytes"
        const val EXTRA_SPEED_BPS = "extra_speed_bps"
        const val EXTRA_CURRENT_FILE_INDEX = "extra_current_file_index"
        const val EXTRA_TOTAL_FILES = "extra_total_files"
        const val EXTRA_IS_GUJARATI = "extra_is_gujarati"
        const val EXTRA_OPEN_HISTORY = "extra_open_history"

        private const val WAKELOCK_TAG = "FastShare:TransferWakeLock"
        private const val WIFILOCK_TAG = "FastShare:TransferWifiLock"
        private const val WAKELOCK_TIMEOUT_MS = 10 * 60_000L
        private const val MIN_UPDATE_INTERVAL_MS = 350L

        private val cancelHandlerRef = AtomicReference<(() -> Unit)?>(null)
        private val shouldRun = AtomicBoolean(false)
        private val isServiceRunning = AtomicBoolean(false)
        private val lastUpdateSentMs = AtomicLong(0L)
        private val completionNotificationSeq = AtomicInteger(0)
        private val actionExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "fastshare-fg-action").apply { isDaemon = true }
        }

        fun setCancelCallback(callback: (() -> Unit)?) {
            cancelHandlerRef.set(callback)
        }

        fun startOrUpdate(
            context: Context,
            state: ActiveTransferState,
            isGujarati: Boolean = false
        ) {
            val now = System.currentTimeMillis()
            val isFinalOrInitial = !isServiceRunning.get() ||
                (state.totalBytes > 0L && state.transferredBytes >= state.totalBytes)
            val prev = lastUpdateSentMs.get()
            if (!isFinalOrInitial && now - prev < MIN_UPDATE_INTERVAL_MS) {
                return
            }
            lastUpdateSentMs.set(now)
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
                putExtra(EXTRA_CURRENT_FILE_INDEX, state.currentFileIndex)
                putExtra(EXTRA_TOTAL_FILES, state.totalFiles)
                putExtra(EXTRA_IS_GUJARATI, isGujarati)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isServiceRunning.get()) {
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
            lastUpdateSentMs.set(0L)
            if (!isServiceRunning.get()) return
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

        fun showCompletedNotification(
            context: Context,
            summary: TransferCompleteSummary,
            isGujarati: Boolean
        ) {
            val doneCount = summary.succeededCount
            if (doneCount <= 0) return
            val appCtx = context.applicationContext
            if (!AndroidPermissionHelper.hasNotificationPermission(appCtx)) return
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            ensureCompletionChannel(nm)

            val isSent = summary.direction == TransferDirection.SENT
            val title = when {
                isGujarati && isSent && doneCount == 1 -> "ફાઇલ મોકલાઈ ગઈ"
                isGujarati && isSent -> "$doneCount ફાઇલો મોકલાઈ ગઈ"
                isGujarati && doneCount == 1 -> "ફાઇલ મળી ગઈ"
                isGujarati -> "$doneCount ફાઇલો મળી ગઈ"
                isSent && doneCount == 1 -> "File sent"
                isSent -> "$doneCount files sent"
                doneCount == 1 -> "File received"
                else -> "$doneCount files received"
            }

            val firstFile = summary.files.firstOrNull { it.status == TransferStatus.DONE }?.fileName
                ?: summary.files.firstOrNull()?.fileName.orEmpty()
            val sizeText = FormatUtils.formatFileSize(summary.totalBytes)
            val body = if (doneCount == 1 && firstFile.isNotBlank()) {
                "$firstFile • ${summary.peerName} • $sizeText"
            } else {
                "${summary.peerName} • $sizeText"
            }

            val openHistoryIntent = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_HISTORY, true)
            }
            val notifId = COMPLETE_NOTIFICATION_ID_BASE + (completionNotificationSeq.getAndIncrement() % 5)
            val contentIntent = PendingIntent.getActivity(
                appCtx,
                notifId,
                openHistoryIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(appCtx, COMPLETE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_fast_share)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(contentIntent)
                .build()

            try {
                nm.notify(notifId, notification)
            } catch (e: SecurityException) {
                Log.w(TAG, "Notification permission missing for completion alert")
            } catch (e: Exception) {
                Log.w(TAG, "Unable to show completion notification: ${e.javaClass.simpleName}")
            }
        }

        fun showTextNotification(
            context: Context,
            senderName: String,
            textPreview: String,
            isGujarati: Boolean
        ) {
            val cleanText = textPreview.trim()
            if (cleanText.isEmpty()) return
            val appCtx = context.applicationContext
            if (!AndroidPermissionHelper.hasNotificationPermission(appCtx)) return
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            ensureCompletionChannel(nm)

            val title = if (isGujarati) {
                "$senderName તરફથી ટેક્સ્ટ મળ્યો"
            } else {
                "Text from $senderName"
            }
            val openAppIntent = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val notifId = COMPLETE_NOTIFICATION_ID_BASE + (completionNotificationSeq.getAndIncrement() % 5)
            val contentIntent = PendingIntent.getActivity(
                appCtx,
                notifId,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(appCtx, COMPLETE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_fast_share)
                .setContentTitle(title)
                .setContentText(cleanText.take(160))
                .setStyle(NotificationCompat.BigTextStyle().bigText(cleanText.take(600)))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(contentIntent)
                .build()

            try {
                nm.notify(notifId, notification)
            } catch (_: Exception) {
            }
        }

        private fun ensureProgressChannel(nm: NotificationManager?) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "File Transfers",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows progress for active Fast Share file transfers"
                    setShowBadge(false)
                }
                nm?.createNotificationChannel(channel)
            }
        }

        private fun ensureCompletionChannel(nm: NotificationManager?) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    COMPLETE_CHANNEL_ID,
                    "Completed Transfers",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Notifies when files finish sending or receiving"
                }
                nm?.createNotificationChannel(channel)
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var notificationManager: NotificationManager? = null
    private var lastIsGujarati: Boolean = false

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        ensureProgressChannel(notificationManager)
        ensureCompletionChannel(notificationManager)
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
                val handler = cancelHandlerRef.get()
                if (handler != null) {
                    // Wait only? No, keep synchronous when running in Robolectric/test environment if needed,
                    // but dispatch off main thread on real Android to avoid socket.close() NetworkOnMainThread/ANR.
                    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() &&
                        Build.FINGERPRINT != "robolectric"
                    ) {
                        actionExecutor.execute { runCatching { handler.invoke() } }
                    } else {
                        runCatching { handler.invoke() }
                    }
                }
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
                val currentFileIndex = intent.getIntExtra(EXTRA_CURRENT_FILE_INDEX, 1).coerceAtLeast(1)
                val totalFiles = intent.getIntExtra(EXTRA_TOTAL_FILES, 1).coerceAtLeast(1)
                val isGujarati = intent.getBooleanExtra(EXTRA_IS_GUJARATI, false)
                lastIsGujarati = isGujarati

                val notification = buildNotification(
                    fileName = fileName,
                    peerName = peerName,
                    isSending = directionName == TransferDirection.SENT.name,
                    transferredBytes = transferred,
                    totalBytes = total,
                    speedBytesPerSec = speed,
                    currentFileIndex = currentFileIndex,
                    totalFiles = totalFiles,
                    isGujarati = isGujarati
                )

                try {
                    if (!isServiceRunning.get()) {
                        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        } else {
                            0
                        }
                        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
                        isServiceRunning.set(true)
                    } else {
                        notificationManager?.notify(NOTIFICATION_ID, notification)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed posting foreground transfer notification: ${e.javaClass.simpleName}")
                    stopAndRelease()
                    return START_NOT_STICKY
                }

                // If transfer finished before onStartCommand ran (fast small-file race), stop cleanly now
                if (!shouldRun.get()) {
                    stopAndRelease()
                    return START_NOT_STICKY
                }
                acquireOrRefreshWakeLock()
            }
            else -> {
                if (!isServiceRunning.get()) {
                    stopSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ (API 35+) dataSync FGS timeout safeguard to prevent system crash
        shouldRun.set(false)
        val handler = cancelHandlerRef.get()
        if (handler != null) {
            actionExecutor.execute { runCatching { handler.invoke() } }
        }
        showTimeoutNotification(lastIsGujarati)
        stopAndRelease()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Release wakelock if process task is swiped away without an active transfer
        if (!isServiceRunning.get()) {
            releaseWakeLock()
        }
    }

    override fun onDestroy() {
        isServiceRunning.set(false)
        releaseWakeLock()
        super.onDestroy()
    }

    private fun stopAndRelease() {
        isServiceRunning.set(false)
        lastUpdateSentMs.set(0L)
        releaseWakeLock()
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun showTimeoutNotification(isGujarati: Boolean) {
        if (!AndroidPermissionHelper.hasNotificationPermission(this)) return
        val nm = notificationManager ?: return
        ensureCompletionChannel(nm)
        val title = if (isGujarati) "ટ્રાન્સફર થોભાવ્યું" else "Transfer paused"
        val body = if (isGujarati) {
            "બેકગ્રાઉન્ડ સમય મર્યાદા પૂરી થઈ. આગળ વધારવા માટે એપ ખોલો."
        } else {
            "Background transfer time limit reached. Open Fast Share to resume."
        }
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val notifId = COMPLETE_NOTIFICATION_ID_BASE + (completionNotificationSeq.getAndIncrement() % 5)
        val contentIntent = PendingIntent.getActivity(
            this,
            notifId,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, COMPLETE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_fast_share)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(contentIntent)
            .build()
        runCatching { nm.notify(notifId, notification) }
    }

    private fun buildNotification(
        fileName: String,
        peerName: String,
        isSending: Boolean,
        transferredBytes: Long,
        totalBytes: Long,
        speedBytesPerSec: Long,
        currentFileIndex: Int,
        totalFiles: Int,
        isGujarati: Boolean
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
        val countTag = if (totalFiles > 1) " ($currentFileIndex/$totalFiles)" else ""
        val titlePrefix = when {
            isGujarati && isSending -> "મોકલી રહ્યું છે$countTag:"
            isGujarati -> "મેળવી રહ્યું છે$countTag:"
            isSending -> "Sending$countTag"
            else -> "Receiving$countTag"
        }
        val etaSuffix = if (isGujarati) "બાકી" else "left"
        val cancelLabel = if (isGujarati) "રદ કરો" else "Cancel"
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
                    append(FormatUtils.formatEta(etaSec, etaSuffix))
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
            .addAction(0, cancelLabel, cancelPendingIntent)
            .build()
    }

    @Suppress("DEPRECATION")
    private fun acquireOrRefreshWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                if (wakeLock == null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
                        setReferenceCounted(false)
                    }
                }
                wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire WakeLock: ${e.javaClass.simpleName}")
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                if (wifiLock == null) {
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm.createWifiLock(mode, WIFILOCK_TAG).apply {
                        setReferenceCounted(false)
                    }
                }
                wifiLock?.takeIf { !it.isHeld }?.acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire WifiLock: ${e.javaClass.simpleName}")
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
        try {
            wifiLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
    }
}

