package io.rightclock;

import android.content.Context;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * Adds live seconds to the pulled-down Quick Settings header Clock ONLY
 * (leaving the status bar clock clean unless status_bar_seconds_too is enabled).
 *
 * Uses WeakHashMap to avoid retaining dead View instances across density,
 * font, or night-mode configuration changes on Android 9–11.
 */
public final class QsClockSecondsHook {

    private static final String CLASS_QS_HEADER =
            "com.android.systemui.qs.QuickStatusBarHeader";
    private static final String CLASS_CLOCK =
            "com.android.systemui.statusbar.policy.Clock";

    private static final Map<TextView, Boolean> QS_CLOCKS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<TextView, Runnable> TICKERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile boolean sQsExpanded = false;

    private QsClockSecondsHook() {
    }

    public static void install(ClassLoader classLoader) {
        Class<?> qsHeaderClass = XposedHelpers.findClassIfExists(CLASS_QS_HEADER, classLoader);
        Class<?> clockClass = XposedHelpers.findClassIfExists(CLASS_CLOCK, classLoader);

        if (clockClass == null) {
            ModuleConfig.logAlways("Clock class not found; cannot hook QS seconds.");
            return;
        }

        // 1. Identify and tag the Clock view living inside QuickStatusBarHeader.
        if (qsHeaderClass != null) {
            XposedHelpers.findAndHookMethod(
                    qsHeaderClass,
                    "onFinishInflate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            View qsHeader = (View) param.thisObject;
                            registerQsHeaderClock(qsHeader);
                        }
                    });

            // Track shade expansion so we only tick every second while pulled down.
            if (hasMethod(qsHeaderClass, "setExpanded", boolean.class)) {
                XposedHelpers.findAndHookMethod(
                        qsHeaderClass,
                        "setExpanded",
                        boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                sQsExpanded = (boolean) param.args[0];
                                ModuleConfig.log("QS expanded=" + sQsExpanded);
                                refreshAllQsClocks();
                            }
                        });
            }

            if (hasMethod(qsHeaderClass, "updateEverything")) {
                XposedHelpers.findAndHookMethod(
                        qsHeaderClass,
                        "updateEverything",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                refreshAllQsClocks();
                            }
                        });
            }
            ModuleConfig.log("Hooked QuickStatusBarHeader");
        }

        // 2. Enable mShowSeconds on targeted Clock instances when AOSP calls updateShowSeconds().
        if (hasMethod(clockClass, "updateShowSeconds")) {
            XposedHelpers.findAndHookMethod(
                    clockClass,
                    "updateShowSeconds",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            TextView clock = (TextView) param.thisObject;
                            if (shouldShowSecondsFor(clock)) {
                                applyShowSecondsField(clock, true);
                                ensureTickerState(clock);
                            }
                        }
                    });
        }

        // 3. Keep TunerService "clock_seconds" changes from turning off QS seconds.
        if (hasMethod(clockClass, "onTuningChanged", String.class, String.class)) {
            XposedHelpers.findAndHookMethod(
                    clockClass,
                    "onTuningChanged",
                    String.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            TextView clock = (TextView) param.thisObject;
                            String key = (String) param.args[0];
                            if ("clock_seconds".equals(key) && shouldShowSecondsFor(clock)) {
                                param.args[1] = "1";
                            }
                        }
                    });
        }

        // 4. Guarantee formatted ":ss" output even if an OEM ROM removed mShowSeconds logic.
        if (hasMethod(clockClass, "getSmallTime")) {
            XposedHelpers.findAndHookMethod(
                    clockClass,
                    "getSmallTime",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            TextView clock = (TextView) param.thisObject;
                            if (!shouldShowSecondsFor(clock)) {
                                return;
                            }
                            CharSequence original = (CharSequence) param.getResult();
                            String formatted = formatWithSeconds(clock.getContext(), original);
                            if (formatted != null) {
                                param.setResult(formatted);
                            }
                        }
                    });
        }

        // 5. Start/stop ticker cleanly on window attach/detach to eliminate battery drain.
        XposedHelpers.findAndHookMethod(
                clockClass,
                "onAttachedToWindow",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        TextView clock = (TextView) param.thisObject;
                        if (shouldShowSecondsFor(clock)) {
                            ensureTickerState(clock);
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                clockClass,
                "onDetachedFromWindow",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        stopTicker((TextView) param.thisObject);
                    }
                });
    }

    private static void registerQsHeaderClock(View qsHeader) {
        try {
            TextView clock = null;

            // Try AOSP field name mClockView first (present in Pie, Q, and R).
            Object fieldVal = getFieldIfExists(qsHeader, "mClockView");
            if (fieldVal instanceof TextView) {
                clock = (TextView) fieldVal;
            }

            // Fallback: lookup @id/clock inside QuickStatusBarHeader.
            if (clock == null) {
                Resources res = qsHeader.getResources();
                int clockId = res.getIdentifier("clock", "id", ModuleConfig.SYSTEMUI_PACKAGE);
                if (clockId != 0) {
                    View v = qsHeader.findViewById(clockId);
                    if (v instanceof TextView) {
                        clock = (TextView) v;
                    }
                }
            }

            // Last-resort fallback: walk children for Clock class.
            if (clock == null && qsHeader instanceof ViewGroup) {
                clock = findClockRecursive((ViewGroup) qsHeader);
            }

            if (clock == null) {
                ModuleConfig.logAlways("Could not locate Clock inside QuickStatusBarHeader.");
                return;
            }

            clock.setSingleLine(true);
            ViewGroup.LayoutParams lp = clock.getLayoutParams();
            if (lp != null && lp.width > 0) {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                clock.setLayoutParams(lp);
            }

            QS_CLOCKS.put(clock, Boolean.TRUE);
            ModuleConfig.log("Registered QS header Clock: " + Integer.toHexString(System.identityHashCode(clock)));

            if (shouldShowSecondsFor(clock)) {
                applyShowSecondsField(clock, true);
                invokeUpdateClock(clock);
                ensureTickerState(clock);
            }
        } catch (Throwable t) {
            ModuleConfig.logAlways("registerQsHeaderClock error: " + t.getMessage());
        }
    }

    private static boolean shouldShowSecondsFor(TextView clock) {
        if (clock == null) {
            return false;
        }
        ModuleConfig.reloadIfChanged();
        boolean isQsClock = Boolean.TRUE.equals(QS_CLOCKS.get(clock));
        if (isQsClock) {
            return ModuleConfig.isQsSecondsEnabled();
        }
        return ModuleConfig.isStatusBarSecondsEnabled();
    }

    private static void applyShowSecondsField(TextView clock, boolean enabled) {
        try {
            if (XposedHelpers.findFieldIfExists(clock.getClass(), "mShowSeconds") != null) {
                XposedHelpers.setBooleanField(clock, "mShowSeconds", enabled);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refreshAllQsClocks() {
        synchronized (QS_CLOCKS) {
            for (TextView clock : QS_CLOCKS.keySet()) {
                if (clock == null) {
                    continue;
                }
                if (shouldShowSecondsFor(clock)) {
                    applyShowSecondsField(clock, true);
                    invokeUpdateClock(clock);
                    ensureTickerState(clock);
                } else {
                    stopTicker(clock);
                }
            }
        }
    }

    private static void ensureTickerState(final TextView clock) {
        if (!clock.isAttachedToWindow()) {
            stopTicker(clock);
            return;
        }

        boolean isQsClock = Boolean.TRUE.equals(QS_CLOCKS.get(clock));
        if (isQsClock && ModuleConfig.isQsSecondsExpandedOnly() && !sQsExpanded && !clock.isShown()) {
            stopTicker(clock);
            return;
        }

        if (TICKERS.containsKey(clock)) {
            return;
        }

        Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!clock.isAttachedToWindow() || !shouldShowSecondsFor(clock)) {
                    stopTicker(clock);
                    return;
                }
                if (isQsClock && ModuleConfig.isQsSecondsExpandedOnly() && !sQsExpanded && !clock.isShown()) {
                    stopTicker(clock);
                    return;
                }
                invokeUpdateClock(clock);
                long now = System.currentTimeMillis();
                long nextDelay = 1000L - (now % 1000L);
                MAIN_HANDLER.postDelayed(this, nextDelay);
            }
        };

        TICKERS.put(clock, tick);
        long now = System.currentTimeMillis();
        MAIN_HANDLER.postDelayed(tick, 1000L - (now % 1000L));
    }

    private static void stopTicker(TextView clock) {
        if (clock == null) {
            return;
        }
        Runnable existing = TICKERS.remove(clock);
        if (existing != null) {
            MAIN_HANDLER.removeCallbacks(existing);
        }
    }

    private static void invokeUpdateClock(TextView clock) {
        try {
            if (hasMethod(clock.getClass(), "updateClock")) {
                XposedHelpers.callMethod(clock, "updateClock");
            }
        } catch (Throwable ignored) {
        }
    }

    private static String formatWithSeconds(Context context, CharSequence original) {
        String mode = ModuleConfig.getTimeFormat();
        boolean use24Hour;
        if (ModuleConfig.FORMAT_24H.equals(mode)) {
            use24Hour = true;
        } else if (ModuleConfig.FORMAT_12H.equals(mode)) {
            use24Hour = false;
        } else {
            use24Hour = DateFormat.is24HourFormat(context);
        }

        boolean showAmPm = ModuleConfig.shouldShowAmPm() && !use24Hour;
        String pattern;
        if (use24Hour) {
            pattern = "HH:mm:ss";
        } else {
            pattern = showAmPm ? "h:mm:ss a" : "h:mm:ss";
        }

        // Preserve custom time string if it already has seconds and matches AM/PM intent.
        if (original != null && countChar(original, ':') >= 2 && !showAmPm) {
            return null;
        }

        SimpleDateFormat sdf = new SimpleDateFormat(pattern, Locale.getDefault());
        return sdf.format(new Date());
    }

    private static int countChar(CharSequence s, char target) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == target) {
                count++;
            }
        }
        return count;
    }

    private static TextView findClockRecursive(ViewGroup root) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child instanceof TextView && child.getClass().getName().endsWith(".Clock")) {
                return (TextView) child;
            }
            if (child instanceof ViewGroup) {
                TextView nested = findClockRecursive((ViewGroup) child);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static Object getFieldIfExists(Object target, String fieldName) {
        try {
            if (XposedHelpers.findFieldIfExists(target.getClass(), fieldName) != null) {
                return XposedHelpers.getObjectField(target, fieldName);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean hasMethod(Class<?> clazz, String name, Class<?>... params) {
        try {
            clazz.getDeclaredMethod(name, params);
            return true;
        } catch (NoSuchMethodException e) {
            try {
                clazz.getMethod(name, params);
                return true;
            } catch (NoSuchMethodException ignored) {
                return false;
            }
        }
    }
}
