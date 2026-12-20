package com.example.service

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight haptic + gentle notification chime helper that respects the user's
 * system ringer/DND mode as well as Fast Share's in-app feedback preference.
 */
object TransferFeedbackHelper {

    private const val TAG = "TransferFeedback"
    private const val ALERT_DEBOUNCE_MS = 1_200L
    private val lastChimeAtMs = AtomicLong(0L)
    private val audioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "fastshare-feedback").apply { isDaemon = true }
    }

    fun playIncomingRequestAlert(context: Context, enabled: Boolean) {
        if (!enabled || isDndSilencingNotifications(context)) return
        vibratePulse(context, durationMs = 70L)
        playNotificationChime(context)
    }

    fun playTransferCompleteAlert(context: Context, enabled: Boolean) {
        if (!enabled || isDndSilencingNotifications(context)) return
        vibratePulse(context, durationMs = 55L)
        playNotificationChime(context)
    }

    private fun isDndSilencingNotifications(context: Context): Boolean {
        return runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            filter == NotificationManager.INTERRUPTION_FILTER_NONE ||
                filter == NotificationManager.INTERRUPTION_FILTER_ALARMS
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun vibratePulse(context: Context, durationMs: Long) {
        runCatching {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager?.ringerMode == AudioManager.RINGER_MODE_SILENT) return

            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() != true) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                vibrator.vibrate(durationMs)
            }
        }.onFailure { err ->
            Log.d(TAG, "Vibration skipped: ${err.javaClass.simpleName}")
        }
    }

    private fun playNotificationChime(context: Context) {
        val now = System.currentTimeMillis()
        val prev = lastChimeAtMs.get()
        if (now - prev < ALERT_DEBOUNCE_MS || !lastChimeAtMs.compareAndSet(prev, now)) {
            return
        }
        val appCtx = context.applicationContext
        audioExecutor.execute {
            runCatching {
                val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (audioManager != null) {
                    if (audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) return@execute
                    if (audioManager.getStreamVolume(AudioManager.STREAM_NOTIFICATION) <= 0) return@execute
                }
                val toneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) ?: return@execute
                val ringtone = RingtoneManager.getRingtone(appCtx, toneUri) ?: return@execute
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    ringtone.audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                }
                ringtone.play()
            }.onFailure { err ->
                Log.d(TAG, "Chime skipped: ${err.javaClass.simpleName}")
            }
        }
    }
}
