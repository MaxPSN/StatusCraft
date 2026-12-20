package dev.SilhouetteX.AOSP

import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge

object Prefs {
    const val PREFS_NAME = "dev.SilhouetteX.AOSP_preferences"

    const val KEY_FORCE_LEGACY = "force_legacy_launcher_recents"
    const val KEY_STRIP_WRAPPER = "strip_forced_legacy_wrapper"
    const val KEY_TRANSPARENT_BG = "transparent_adaptive_bg"
    const val KEY_COLOR_NOTIF_ICONS = "color_notification_icons"
    const val KEY_TRANSPARENT_NOTIF_BG = "transparent_notification_bg"
    const val KEY_CLOCK_RIGHT = "clock_right_side"
    const val KEY_CLOCK_AM_PM = "clock_show_am_pm"
    const val KEY_REMOVE_PRIVACY_PADDING = "remove_privacy_indicator_padding"
    const val KEY_WIFI_GEN = "wifi_generation_icons"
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
            // Do NOT call makeWorldReadable() from inside hooked target processes;
            // LSPosed manages xposedsharedprefs visibility automatically.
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
            if (p.contains(key)) {
                p.getBoolean(key, fallback)
            } else {
                fallback
            }
        } catch (_: Throwable) {
            fallback
        }
    }

    val forceLegacyLauncherRecents: Boolean
        get() = getBool(KEY_FORCE_LEGACY, true)

    val stripForcedLegacyWrapper: Boolean
        get() = getBool(KEY_STRIP_WRAPPER, true)

    val transparentAdaptiveBackground: Boolean
        get() = getBool(KEY_TRANSPARENT_BG, true)

    val colorNotificationIcons: Boolean
        get() = getBool(KEY_COLOR_NOTIF_ICONS, true)

    val transparentNotificationBackground: Boolean
        get() = getBool(KEY_TRANSPARENT_NOTIF_BG, true)

    val clockRightSide: Boolean
        get() = getBool(KEY_CLOCK_RIGHT, true)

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
