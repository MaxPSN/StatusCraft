package dev.SilhouetteX.AOSP

import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge

object Prefs {
    const val PREFS_NAME = "dev.SilhouetteX.AOSP_preferences"

    const val KEY_FORCE_LEGACY = "force_legacy_launcher_recents"
    const val KEY_LEGACY_BLACKLIST = "legacy_icon_blacklist"
    const val KEY_COLOR_NOTIF_ICONS = "color_notification_icons"
    const val KEY_TRANSPARENT_NOTIF_BG = "transparent_notification_bg"
    const val KEY_CLOCK_RIGHT = "clock_right_side"
    const val KEY_CLOCK_GAP_DP = "clock_gap_dp"
    const val KEY_CLOCK_AM_PM = "clock_show_am_pm"
    const val KEY_REMOVE_PRIVACY_PADDING = "remove_privacy_indicator_padding"
    const val KEY_WIFI_GEN = "wifi_generation_icons"
    const val KEY_DEBUG_LOG = "debug_logging"

    private const val DEFAULT_BLACKLIST_RAW = "com.example.unityapp"

    @Volatile
    private var cachedPrefs: XSharedPreferences? = null

    @Volatile
    private var lastCheckMs: Long = 0L

    private fun prefs(): XSharedPreferences? {
        val current = cachedPrefs
        if (current != null) {
            val now = System.currentTimeMillis()
            if (now - lastCheckMs > 600L) {
                lastCheckMs = now
                try {
                    if (current.hasFileChanged()) {
                        current.reload()
                        log("Prefs", "Reloaded changed preferences from disk")
                    }
                } catch (_: Throwable) {
                    // Ignore transient read errors during boot
                }
            }
            return current
        }

        return try {
            XSharedPreferences("dev.SilhouetteX.AOSP", PREFS_NAME).also {
                it.reload()
                cachedPrefs = it
                lastCheckMs = System.currentTimeMillis()
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun reload() {
        lastCheckMs = 0L
        try {
            cachedPrefs?.reload() ?: prefs()
        } catch (_: Throwable) {
            // Safe fallback until CE storage unlocks
        }
    }

    private fun getBool(key: String, fallback: Boolean): Boolean {
        val p = prefs() ?: return fallback
        return try {
            if (p.contains(key)) p.getBoolean(key, fallback) else fallback
        } catch (_: Throwable) {
            fallback
        }
    }

    private fun getString(key: String, fallback: String): String {
        val p = prefs() ?: return fallback
        return try {
            p.getString(key, fallback) ?: fallback
        } catch (_: Throwable) {
            fallback
        }
    }

    val forceLegacyLauncherRecents: Boolean
        get() = getBool(KEY_FORCE_LEGACY, true)

    val legacyIconBlacklist: Set<String>
        get() {
            val raw = getString(KEY_LEGACY_BLACKLIST, DEFAULT_BLACKLIST_RAW)
            return raw.split(',', '\n', '\r', ';', ' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }

    fun isBlacklisted(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return packageName in legacyIconBlacklist
    }

    val colorNotificationIcons: Boolean
        get() = getBool(KEY_COLOR_NOTIF_ICONS, true)

    val transparentNotificationBackground: Boolean
        get() = getBool(KEY_TRANSPARENT_NOTIF_BG, true)

    val clockRightSide: Boolean
        get() = getBool(KEY_CLOCK_RIGHT, true)

    val clockGapDp: Int
        get() {
            val raw = getString(KEY_CLOCK_GAP_DP, "2")
            return raw.trim().toIntOrNull()?.coerceIn(0, 16) ?: 2
        }

    val clockShowAmPm: Boolean
        get() = getBool(KEY_CLOCK_AM_PM, false)

    val removePrivacyIndicatorPadding: Boolean
        get() = getBool(KEY_REMOVE_PRIVACY_PADDING, true)

    val wifiGenerationIcons: Boolean
        get() = getBool(KEY_WIFI_GEN, true)

    val debugLogging: Boolean
        get() = getBool(KEY_DEBUG_LOG, false)

    fun log(tag: String, message: String) {
        if (debugLogging) {
            XposedBridge.log("[SilhouetteX][$tag] $message")
        }
    }
}
