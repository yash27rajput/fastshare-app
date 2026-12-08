package com.example.network

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Version-aware Android runtime permission helper supporting Android 7.0 (API 24) through Android 16 (API 36).
 *
 * - Storage selection uses zero-permission SAF (OpenMultipleDocuments / OpenDocumentTree)
 *   and Android Photo Picker (PickMultipleVisualMedia), so broad storage permissions are never required.
 * - POST_NOTIFICATIONS is only a runtime permission on Android 13+ (API 33+).
 * - CAMERA is optional and only requested on-demand when scanning QR codes.
 */
object AndroidPermissionHelper {

    fun requiresNotificationRuntimePermission(sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        return sdkInt >= Build.VERSION_CODES.TIRAMISU
    }

    @SuppressLint("InlinedApi")
    fun hasNotificationPermission(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        if (!requiresNotificationRuntimePermission(sdkInt)) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasCameraPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun requiresForegroundServiceDataSyncPermission(sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        return sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    }

    fun requiresLegacyStoragePermission(@Suppress("UNUSED_PARAMETER") sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        // Fast Share uses SAF + Photo Picker + MediaStore/app-private storage across API 24-36;
        // broad READ/WRITE_EXTERNAL_STORAGE is never requested.
        return false
    }

    @SuppressLint("InlinedApi")
    fun runtimePermissionsForStartup(sdkInt: Int = Build.VERSION.SDK_INT): List<String> {
        return if (requiresNotificationRuntimePermission(sdkInt)) {
            listOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyList()
        }
    }
}
