package com.example.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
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
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.fastShareDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "fast_share_settings"
)

class SettingsRepository(private val context: Context) {

    private val defaultDeviceName: String = NetworkUtils.getRealDeviceName(context)

    private object Keys {
        val DEVICE_NAME = stringPreferencesKey("device_name")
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

    fun getDefaultDeviceName(): String = defaultDeviceName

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
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                ?.toSet()
                ?: emptySet()
            UserSettings(
                deviceName = prefs[Keys.DEVICE_NAME]?.takeIf { it.isNotBlank() } ?: defaultDeviceName,
                language = language,
                autoOptimization = prefs[Keys.AUTO_OPTIMIZATION] ?: true,
                turboMode = prefs[Keys.TURBO_MODE] ?: true,
                autoAccept = prefs[Keys.AUTO_ACCEPT] ?: false,
                themeMode = themeMode,
                saveFolderUri = prefs[Keys.SAVE_FOLDER_URI],
                saveFolderDisplayPath = prefs[Keys.SAVE_FOLDER_DISPLAY_PATH],
                trustedDevices = trusted,
                feedbackAlertsEnabled = prefs[Keys.FEEDBACK_ALERTS] ?: true
            )
        }

    suspend fun updateSettings(settings: UserSettings) {
        val cleanName = settings.deviceName.trim().take(32).ifBlank { defaultDeviceName }
        val cleanTrusted = settings.trustedDevices.map { it.trim().take(64) }.filter { it.isNotBlank() }.toSet()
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
                prefs[Keys.SAVE_FOLDER_URI] = settings.saveFolderUri
                prefs[Keys.SAVE_FOLDER_DISPLAY_PATH] =
                    settings.saveFolderDisplayPath ?: settings.saveFolderUri
            }
        }
    }

    suspend fun updateSaveFolder(uri: String?, displayPath: String?) {
        context.fastShareDataStore.edit { prefs ->
            if (uri.isNullOrBlank()) {
                prefs.remove(Keys.SAVE_FOLDER_URI)
                prefs.remove(Keys.SAVE_FOLDER_DISPLAY_PATH)
            } else {
                prefs[Keys.SAVE_FOLDER_URI] = uri
                prefs[Keys.SAVE_FOLDER_DISPLAY_PATH] = displayPath ?: uri
            }
        }
    }

    suspend fun setTrustedDevice(deviceName: String, trusted: Boolean) {
        val normalized = deviceName.trim().take(64)
        if (normalized.isBlank()) return
        context.fastShareDataStore.edit { prefs ->
            val current = prefs[Keys.TRUSTED_DEVICES]?.toMutableSet() ?: mutableSetOf()
            if (trusted) {
                current.removeAll { it.equals(normalized, ignoreCase = true) }
                current.add(normalized)
            } else {
                current.removeAll { it.equals(normalized, ignoreCase = true) }
            }
            prefs[Keys.TRUSTED_DEVICES] = current
        }
    }

    suspend fun toggleLanguage(current: AppLanguage) {
        val next = if (current == AppLanguage.GUJARATI) AppLanguage.ENGLISH else AppLanguage.GUJARATI
        context.fastShareDataStore.edit { prefs ->
            prefs[Keys.LANGUAGE] = next.code
        }
    }
}
