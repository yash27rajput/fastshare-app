package com.example.data.repository

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AppLanguage
import com.example.model.ThemeMode
import com.example.model.UserSettings
import com.example.network.NetworkUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.util.Locale
import java.util.UUID

private val Context.fastShareDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "fast_share_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

class SettingsRepository(private val context: Context) {

    companion object {
        const val MAX_DEVICE_NAME_LENGTH = 64
        private val CONTROL_CHARS_REGEX = Regex("[\\u0000-\\u001F\\u007F]")

        fun normalizeDeviceName(raw: String?, maxLength: Int = MAX_DEVICE_NAME_LENGTH): String {
            return raw
                ?.replace(CONTROL_CHARS_REGEX, "")
                ?.trim()
                ?.take(maxLength)
                .orEmpty()
        }

        fun normalizePeerName(raw: String?): String = normalizeDeviceName(raw, MAX_DEVICE_NAME_LENGTH)

        fun deduplicateTrustedDevices(names: Collection<String>): Set<String> {
            val byLower = LinkedHashMap<String, String>()
            for (raw in names) {
                val cleaned = normalizePeerName(raw)
                if (cleaned.isNotBlank()) {
                    val key = cleaned.lowercase(Locale.US)
                    byLower[key] = cleaned
                }
            }
            return byLower.values.toSet()
        }
    }

    private val cachedDefaultDeviceName: String by lazy {
        normalizeDeviceName(NetworkUtils.getRealDeviceName(context)).ifBlank { "Android Device" }
    }

    private object Keys {
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val INSTALL_ID = stringPreferencesKey("install_id")
        val LANGUAGE = stringPreferencesKey("language")
        val AUTO_OPTIMIZATION = booleanPreferencesKey("auto_optimization")
        val TURBO_MODE = booleanPreferencesKey("turbo_mode")
        val AUTO_ACCEPT = booleanPreferencesKey("auto_accept")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SAVE_FOLDER_URI = stringPreferencesKey("save_folder_uri")
        val SAVE_FOLDER_DISPLAY_PATH = stringPreferencesKey("save_folder_display_path")
        val TRUSTED_DEVICES = stringSetPreferencesKey("trusted_devices")
        val FEEDBACK_ALERTS = booleanPreferencesKey("feedback_alerts")
    }

    fun getDefaultDeviceName(): String = cachedDefaultDeviceName

    suspend fun getOrCreateInstallId(): String {
        val existing = context.fastShareDataStore.data
            .catch { exception ->
                if (exception is IOException) emit(emptyPreferences()) else throw exception
            }
            .map { prefs -> prefs[Keys.INSTALL_ID] }
            .first()
        if (!existing.isNullOrBlank()) return existing
        var created = ""
        context.fastShareDataStore.edit { prefs ->
            val current = prefs[Keys.INSTALL_ID]
            if (!current.isNullOrBlank()) {
                created = current
            } else {
                created = UUID.randomUUID().toString().replace("-", "").take(16)
                prefs[Keys.INSTALL_ID] = created
            }
        }
        return created
    }

    val settingsFlow: Flow<UserSettings> = context.fastShareDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val langCode = prefs[Keys.LANGUAGE] ?: AppLanguage.GUJARATI.code
            val language = if (langCode == AppLanguage.ENGLISH.code) {
                AppLanguage.ENGLISH
            } else {
                AppLanguage.GUJARATI
            }
            val themeCode = prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.code
            val themeMode = when (themeCode) {
                ThemeMode.DARK.code -> ThemeMode.DARK
                ThemeMode.LIGHT.code -> ThemeMode.LIGHT
                else -> ThemeMode.SYSTEM
            }
            val trusted = prefs[Keys.TRUSTED_DEVICES]
                ?.let { deduplicateTrustedDevices(it) }
                ?: emptySet()
            val rawSaveUri = prefs[Keys.SAVE_FOLDER_URI]?.takeIf { it.isNotBlank() }
            val rawDisplayPath = prefs[Keys.SAVE_FOLDER_DISPLAY_PATH]?.takeIf { it.isNotBlank() }
            val cleanDisplayPath = when {
                rawSaveUri == null -> null
                rawDisplayPath != null && !rawDisplayPath.startsWith("content://") -> rawDisplayPath
                else -> runCatching { NetworkUtils.formatTreeUriDisplayPath(rawSaveUri.toUri()) }.getOrNull()
                    ?.takeIf { !it.startsWith("content://") }
            }
            UserSettings(
                deviceName = normalizeDeviceName(prefs[Keys.DEVICE_NAME]).ifBlank { cachedDefaultDeviceName },
                language = language,
                autoOptimization = prefs[Keys.AUTO_OPTIMIZATION] ?: true,
                turboMode = prefs[Keys.TURBO_MODE] ?: true,
                autoAccept = prefs[Keys.AUTO_ACCEPT] ?: false,
                themeMode = themeMode,
                saveFolderUri = rawSaveUri,
                saveFolderDisplayPath = cleanDisplayPath,
                trustedDevices = trusted,
                feedbackAlertsEnabled = prefs[Keys.FEEDBACK_ALERTS] ?: true
            )
        }

    /**
     * Verifies that any persisted SAF save-folder URI still has read+write grant on this device.
     * Clears stale/restored URIs safely so future exports fall back to Downloads/FastShare.
     */
    suspend fun verifyAndPruneSaveFolderPermission(): Boolean {
        val currentUri = context.fastShareDataStore.data
            .catch { exception ->
                if (exception is IOException) emit(emptyPreferences()) else throw exception
            }
            .map { prefs -> prefs[Keys.SAVE_FOLDER_URI] }
            .first()
            ?.takeIf { it.isNotBlank() } ?: return true

        val stillGranted = runCatching {
            val target: Uri = currentUri.toUri()
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri == target && perm.isReadPermission && perm.isWritePermission
            }
        }.getOrDefault(false)

        if (!stillGranted) {
            updateSaveFolder(null, null)
            return false
        }
        return true
    }

    suspend fun updateSettings(settings: UserSettings) {
        val cleanName = normalizeDeviceName(settings.deviceName).ifBlank { cachedDefaultDeviceName }
        val cleanTrusted = deduplicateTrustedDevices(settings.trustedDevices)
        context.fastShareDataStore.edit { prefs ->
            prefs[Keys.DEVICE_NAME] = cleanName
            prefs[Keys.LANGUAGE] = settings.language.code
            prefs[Keys.AUTO_OPTIMIZATION] = settings.autoOptimization
            prefs[Keys.TURBO_MODE] = settings.turboMode
            prefs[Keys.AUTO_ACCEPT] = settings.autoAccept
            prefs[Keys.THEME_MODE] = settings.themeMode.code
            prefs[Keys.TRUSTED_DEVICES] = cleanTrusted
            prefs[Keys.FEEDBACK_ALERTS] = settings.feedbackAlertsEnabled
            if (settings.saveFolderUri.isNullOrBlank()) {
                prefs.remove(Keys.SAVE_FOLDER_URI)
                prefs.remove(Keys.SAVE_FOLDER_DISPLAY_PATH)
            } else {
                val display = settings.saveFolderDisplayPath
                    ?.takeIf { it.isNotBlank() && !it.startsWith("content://") }
                    ?: NetworkUtils.formatTreeUriDisplayPath(settings.saveFolderUri.toUri())
                        .takeIf { !it.startsWith("content://") }
                prefs[Keys.SAVE_FOLDER_URI] = settings.saveFolderUri
                if (display != null) {
                    prefs[Keys.SAVE_FOLDER_DISPLAY_PATH] = display
                } else {
                    prefs.remove(Keys.SAVE_FOLDER_DISPLAY_PATH)
                }
            }
        }
    }

    /**
     * Atomic per-key update for core preferences so concurrent changes to saveFolderUri
     * or trustedDevices are never overwritten by a stale UserSettings snapshot.
     */
    suspend fun updateCoreSettings(
        deviceName: String,
        language: AppLanguage,
        autoOptimization: Boolean,
        turboMode: Boolean,
        autoAccept: Boolean,
        themeMode: ThemeMode,
        feedbackAlertsEnabled: Boolean,
        trustedDevices: Set<String>
    ) {
        val cleanName = normalizeDeviceName(deviceName).ifBlank { cachedDefaultDeviceName }
        val cleanTrusted = deduplicateTrustedDevices(trustedDevices)
        context.fastShareDataStore.edit { prefs ->
            prefs[Keys.DEVICE_NAME] = cleanName
            prefs[Keys.LANGUAGE] = language.code
            prefs[Keys.AUTO_OPTIMIZATION] = autoOptimization
            prefs[Keys.TURBO_MODE] = turboMode
            prefs[Keys.AUTO_ACCEPT] = autoAccept
            prefs[Keys.THEME_MODE] = themeMode.code
            prefs[Keys.FEEDBACK_ALERTS] = feedbackAlertsEnabled
            prefs[Keys.TRUSTED_DEVICES] = cleanTrusted
        }
    }

    suspend fun updateDeviceName(deviceName: String) {
        val cleanName = normalizeDeviceName(deviceName).ifBlank { cachedDefaultDeviceName }
        context.fastShareDataStore.edit { prefs -> prefs[Keys.DEVICE_NAME] = cleanName }
    }

    suspend fun updateLanguage(language: AppLanguage) {
        context.fastShareDataStore.edit { prefs -> prefs[Keys.LANGUAGE] = language.code }
    }

    suspend fun updateThemeMode(themeMode: ThemeMode) {
        context.fastShareDataStore.edit { prefs -> prefs[Keys.THEME_MODE] = themeMode.code }
    }

    suspend fun updateAutoAccept(enabled: Boolean) {
        context.fastShareDataStore.edit { prefs -> prefs[Keys.AUTO_ACCEPT] = enabled }
    }

    suspend fun updateAutoOptimization(enabled: Boolean) {
        context.fastShareDataStore.edit { prefs -> prefs[Keys.AUTO_OPTIMIZATION] = enabled }
    }

    suspend fun updateTurboMode(enabled: Boolean) {
        context.fastShareDataStore.edit { prefs -> prefs[Keys.TURBO_MODE] = enabled }
    }

    suspend fun updateFeedbackAlerts(enabled: Boolean) {
        context.fastShareDataStore.edit { prefs -> prefs[Keys.FEEDBACK_ALERTS] = enabled }
    }

    suspend fun updateSaveFolder(uri: String?, displayPath: String?) {
        context.fastShareDataStore.edit { prefs ->
            if (uri.isNullOrBlank()) {
                prefs.remove(Keys.SAVE_FOLDER_URI)
                prefs.remove(Keys.SAVE_FOLDER_DISPLAY_PATH)
            } else {
                val cleanDisplay = displayPath
                    ?.takeIf { it.isNotBlank() && !it.startsWith("content://") }
                    ?: runCatching { NetworkUtils.formatTreeUriDisplayPath(uri.toUri()) }.getOrNull()
                        ?.takeIf { !it.startsWith("content://") }
                prefs[Keys.SAVE_FOLDER_URI] = uri
                if (cleanDisplay != null) {
                    prefs[Keys.SAVE_FOLDER_DISPLAY_PATH] = cleanDisplay
                } else {
                    prefs.remove(Keys.SAVE_FOLDER_DISPLAY_PATH)
                }
            }
        }
    }

    suspend fun setTrustedDevice(deviceName: String, trusted: Boolean) {
        val normalized = normalizePeerName(deviceName)
        if (normalized.isBlank()) return
        context.fastShareDataStore.edit { prefs ->
            val current = prefs[Keys.TRUSTED_DEVICES]?.toMutableSet() ?: mutableSetOf()
            if (trusted) {
                current.removeAll { it.equals(normalized, ignoreCase = true) }
                current.add(normalized)
            } else {
                current.removeAll { it.equals(normalized, ignoreCase = true) }
            }
            prefs[Keys.TRUSTED_DEVICES] = deduplicateTrustedDevices(current)
        }
    }

    suspend fun toggleLanguage() {
        context.fastShareDataStore.edit { prefs ->
            val currentCode = prefs[Keys.LANGUAGE] ?: AppLanguage.GUJARATI.code
            val next = if (currentCode == AppLanguage.GUJARATI.code) {
                AppLanguage.ENGLISH
            } else {
                AppLanguage.GUJARATI
            }
            prefs[Keys.LANGUAGE] = next.code
        }
    }
}
