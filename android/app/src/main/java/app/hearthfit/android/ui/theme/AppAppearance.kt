package app.hearthfit.android.ui.theme

import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import androidx.compose.runtime.compositionLocalOf
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-selected app appearance preference.
 * Defaults to [System], following the Android OS light/dark setting live.
 */
enum class AppAppearance(
    val storageValue: String,
    val label: String,
) {
    System("system", "System"),
    Light("light", "Light"),
    Dark("dark", "Dark");

    fun resolvesDark(systemIsDark: Boolean): Boolean = when (this) {
        System -> systemIsDark
        Light -> false
        Dark -> true
    }

    companion object {
        fun fromStorage(raw: String?): AppAppearance {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT)
            return entries.firstOrNull { it.storageValue == normalized } ?: System
        }
    }
}

/**
 * Persists [AppAppearance] locally in SharedPreferences and mirrors it to Android 12+'s
 * per-app [UiModeManager.setApplicationNightMode] so even the cold-start launch window
 * uses the matching light/dark resource without a flash.
 */
class AppAppearanceStore(
    private val context: Context,
    prefsName: String = PREFS_NAME,
    private val syncPlatformNightMode: Boolean = true,
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    private val _appearance = MutableStateFlow(
        AppAppearance.fromStorage(prefs.getString(KEY_APPEARANCE, null)),
    )
    val appearance: StateFlow<AppAppearance> = _appearance.asStateFlow()

    private val _blockScreenshots = MutableStateFlow(prefs.getBoolean(KEY_BLOCK_SCREENSHOTS, false))
    val blockScreenshots = _blockScreenshots.asStateFlow()

    fun setBlockScreenshots(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BLOCK_SCREENSHOTS, enabled).apply()
        _blockScreenshots.value = enabled
    }

    fun setAppearance(next: AppAppearance) {
        if (_appearance.value == next && prefs.getString(KEY_APPEARANCE, null) == next.storageValue) {
            return
        }
        prefs.edit().putString(KEY_APPEARANCE, next.storageValue).commit()
        _appearance.value = next
        if (syncPlatformNightMode) {
            applyPlatformNightMode(next)
        }
    }

    fun applyPlatformNightMode(mode: AppAppearance = _appearance.value) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching {
            val uiModeManager = context.applicationContext.getSystemService(UiModeManager::class.java)
                ?: return
            val platformMode = when (mode) {
                AppAppearance.System -> UiModeManager.MODE_NIGHT_AUTO
                AppAppearance.Light -> UiModeManager.MODE_NIGHT_NO
                AppAppearance.Dark -> UiModeManager.MODE_NIGHT_YES
            }
            uiModeManager.setApplicationNightMode(platformMode)
        }
    }

    companion object {
        const val PREFS_NAME = "hearthfit_appearance"
        const val KEY_APPEARANCE = "appearance"
        private const val KEY_BLOCK_SCREENSHOTS = "block_screenshots"

        fun isConfigurationDark(configuration: Configuration): Boolean =
            (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}

val LocalAppAppearanceStore = compositionLocalOf<AppAppearanceStore?> { null }
