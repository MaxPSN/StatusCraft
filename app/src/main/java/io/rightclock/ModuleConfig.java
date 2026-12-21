package io.rightclock;

import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;

/**
 * Shared configuration keys and defaults read inside com.android.systemui
 * via LSPosed's New XSharedPreferences API (xposedminversion >= 93).
 */
public final class ModuleConfig {

    public static final String PACKAGE_NAME = "io.rightclock";
    public static final String SYSTEMUI_PACKAGE = "com.android.systemui";
    public static final String PREFS_NAME = "module_prefs";
    public static final String LOG_TAG = "RightClockQS";

    // Preference keys
    public static final String KEY_ENABLE_RIGHT_CLOCK = "enable_right_clock";
    public static final String KEY_CLOCK_PLACEMENT = "clock_placement";
    public static final String KEY_CLOCK_START_PADDING_DP = "clock_start_padding_dp";
    public static final String KEY_CLOCK_END_PADDING_DP = "clock_end_padding_dp";
    public static final String KEY_RESPECT_CUTOUT = "respect_cutout_margin";

    public static final String KEY_ENABLE_QS_SECONDS = "enable_qs_seconds";
    public static final String KEY_QS_SECONDS_EXPANDED_ONLY = "qs_seconds_expanded_only";
    public static final String KEY_STATUS_BAR_SECONDS_TOO = "status_bar_seconds_too";
    public static final String KEY_TIME_FORMAT = "time_format";
    public static final String KEY_SHOW_AM_PM = "show_am_pm";
    public static final String KEY_DEBUG_LOGS = "debug_logs";

    // Clock placement values
    public static final String PLACEMENT_RIGHT_OF_BATTERY = "right_of_battery";
    public static final String PLACEMENT_LEFT_OF_BATTERY = "left_of_battery";
    public static final String PLACEMENT_STATUS_BAR_END = "status_bar_end";

    // Time format values
    public static final String FORMAT_SYSTEM = "system";
    public static final String FORMAT_12H = "12h";
    public static final String FORMAT_24H = "24h";

    // Generated defaults
    public static final boolean DEFAULT_ENABLE_RIGHT_CLOCK = true;
    public static final String DEFAULT_CLOCK_PLACEMENT = "right_of_battery";
    public static final int DEFAULT_CLOCK_START_PADDING_DP = 1;
    public static final int DEFAULT_CLOCK_END_PADDING_DP = 1;
    public static final boolean DEFAULT_RESPECT_CUTOUT = true;

    public static final boolean DEFAULT_ENABLE_QS_SECONDS = true;
    public static final boolean DEFAULT_QS_SECONDS_EXPANDED_ONLY = true;
    public static final boolean DEFAULT_STATUS_BAR_SECONDS_TOO = false;
    public static final String DEFAULT_TIME_FORMAT = "system";
    public static final boolean DEFAULT_SHOW_AM_PM = false;
    public static final boolean DEFAULT_DEBUG_LOGS = false;

    private static volatile XSharedPreferences sPrefs;

    private ModuleConfig() {
    }

    public static synchronized XSharedPreferences getPrefs() {
        if (sPrefs == null) {
            try {
                XSharedPreferences prefs = new XSharedPreferences(PACKAGE_NAME, PREFS_NAME);
                sPrefs = prefs;
            } catch (Throwable t) {
                logAlways("Failed to initialize XSharedPreferences: " + t.getMessage());
            }
        }
        return sPrefs;
    }

    public static void reloadIfChanged() {
        XSharedPreferences prefs = getPrefs();
        if (prefs != null && prefs.hasFileChanged()) {
            prefs.reload();
        }
    }

    public static boolean isRightClockEnabled() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getBoolean(KEY_ENABLE_RIGHT_CLOCK, DEFAULT_ENABLE_RIGHT_CLOCK) : DEFAULT_ENABLE_RIGHT_CLOCK;
    }

    public static String getClockPlacement() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getString(KEY_CLOCK_PLACEMENT, DEFAULT_CLOCK_PLACEMENT) : DEFAULT_CLOCK_PLACEMENT;
    }

    public static int getClockStartPaddingDp() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getInt(KEY_CLOCK_START_PADDING_DP, DEFAULT_CLOCK_START_PADDING_DP) : DEFAULT_CLOCK_START_PADDING_DP;
    }

    public static int getClockEndPaddingDp() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getInt(KEY_CLOCK_END_PADDING_DP, DEFAULT_CLOCK_END_PADDING_DP) : DEFAULT_CLOCK_END_PADDING_DP;
    }

    public static boolean shouldRespectCutout() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getBoolean(KEY_RESPECT_CUTOUT, DEFAULT_RESPECT_CUTOUT) : DEFAULT_RESPECT_CUTOUT;
    }

    public static boolean isQsSecondsEnabled() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getBoolean(KEY_ENABLE_QS_SECONDS, DEFAULT_ENABLE_QS_SECONDS) : DEFAULT_ENABLE_QS_SECONDS;
    }

    public static boolean isQsSecondsExpandedOnly() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getBoolean(KEY_QS_SECONDS_EXPANDED_ONLY, DEFAULT_QS_SECONDS_EXPANDED_ONLY) : DEFAULT_QS_SECONDS_EXPANDED_ONLY;
    }

    public static boolean isStatusBarSecondsEnabled() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getBoolean(KEY_STATUS_BAR_SECONDS_TOO, DEFAULT_STATUS_BAR_SECONDS_TOO) : DEFAULT_STATUS_BAR_SECONDS_TOO;
    }

    public static String getTimeFormat() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getString(KEY_TIME_FORMAT, DEFAULT_TIME_FORMAT) : DEFAULT_TIME_FORMAT;
    }

    public static boolean shouldShowAmPm() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getBoolean(KEY_SHOW_AM_PM, DEFAULT_SHOW_AM_PM) : DEFAULT_SHOW_AM_PM;
    }

    public static boolean isDebugLogging() {
        XSharedPreferences p = getPrefs();
        return p != null ? p.getBoolean(KEY_DEBUG_LOGS, DEFAULT_DEBUG_LOGS) : DEFAULT_DEBUG_LOGS;
    }

    public static void log(String message) {
        if (isDebugLogging()) {
            XposedBridge.log("[" + LOG_TAG + "] " + message);
        }
    }

    public static void logAlways(String message) {
        XposedBridge.log("[" + LOG_TAG + "] " + message);
    }
}
