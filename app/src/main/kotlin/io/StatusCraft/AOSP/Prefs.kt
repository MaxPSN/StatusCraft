package io.StatusCraft.AOSP

import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge

object Prefs {
    const val PREFS_NAME = "io.StatusCraft.AOSP_preferences"

    const val KEY_COLOR_NOTIF_ICONS = "color_notification_icons"
    const val KEY_TRANSPARENT_NOTIF_BG = "transparent_notification_bg"
    const val KEY_CLOCK_RIGHT = "clock_right_side"
    const val KEY_CLOCK_GAP_DP = "clock_gap_dp"
    const val KEY_QS_CLOCK_SECONDS = "qs_clock_show_seconds"
    const val KEY_CLOCK_AM_PM = "clock_show_am_pm"
    const val KEY_REMOVE_PRIVACY_PADDING = "remove_privacy_indicator_padding"
    const val KEY_WIFI_GEN = "wifi_generation_icons"
    const val KEY_WIFI_QS_TILE = "wifi_qs_tile_generation"
    const val KEY_FIX_QS_HEADER_TINT = "fix_qs_header_wifi_tint"
    const val KEY_DEBUG_LOG = "debug_logging"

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
            XSharedPreferences("io.StatusCraft.AOSP", PREFS_NAME).also {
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

    val qsClockShowSeconds: Boolean
        get() = getBool(KEY_QS_CLOCK_SECONDS, true)

    val clockShowAmPm: Boolean
        get() = getBool(KEY_CLOCK_AM_PM, false)

    val removePrivacyIndicatorPadding: Boolean
        get() = getBool(KEY_REMOVE_PRIVACY_PADDING, true)

    val wifiGenerationIcons: Boolean
        get() = getBool(KEY_WIFI_GEN, true)

    val wifiQsTileGeneration: Boolean
        get() = getBool(KEY_WIFI_QS_TILE, true)

    val fixQsHeaderWifiTint: Boolean
        get() = getBool(KEY_FIX_QS_HEADER_TINT, true)

    val debugLogging: Boolean
        get() = getBool(KEY_DEBUG_LOG, false)

    fun log(tag: String, message: String) {
        if (debugLogging) {
            XposedBridge.log("[StatusCraft][$tag] $message")
        }
    }
}
