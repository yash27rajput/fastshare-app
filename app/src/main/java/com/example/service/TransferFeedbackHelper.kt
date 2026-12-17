package com.example.service

import android.content.Context
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * Lightweight haptic + gentle notification chime helper that respects the user's
 * system ringer/DND mode as well as Fast Share's in-app feedback preference.
 */
object TransferFeedbackHelper {

    private const val TAG = "TransferFeedback"

    fun playIncomingRequestAlert(context: Context, enabled: Boolean) {
        if (!enabled) return
        vibratePulse(context, durationMs = 70L)
        playNotificationChime(context)
    }

    fun playTransferCompleteAlert(context: Context, enabled: Boolean) {
        if (!enabled) return
        vibratePulse(context, durationMs = 55L)
        playNotificationChime(context)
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
        runCatching {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager != null && audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
                return
            }
            val toneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) ?: return
            val ringtone = RingtoneManager.getRingtone(context.applicationContext, toneUri) ?: return
            ringtone.play()
        }.onFailure { err ->
            Log.d(TAG, "Chime skipped: ${err.javaClass.simpleName}")
        }
    }
}
