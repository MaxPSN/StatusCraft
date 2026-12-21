package io.rightclock;

import android.os.Build;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Entry point registered in assets/xposed_init.
 * Hooks com.android.systemui exclusively using Java runtime view hooks,
 * avoiding fragile resource-replacement flags that vary across LSPosed versions.
 */
public class MainHook implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!ModuleConfig.SYSTEMUI_PACKAGE.equals(lpparam.packageName)) {
            return;
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || Build.VERSION.SDK_INT > Build.VERSION_CODES.R) {
            ModuleConfig.logAlways("Skipping hooks: unsupported Android API " + Build.VERSION.SDK_INT + " (supports 28–30).");
            return;
        }

        ModuleConfig.reloadIfChanged();
        ModuleConfig.logAlways("Loaded in " + lpparam.packageName + " (API " + Build.VERSION.SDK_INT + ")");

        // Install Status Bar right-clock relocation hook
        try {
            StatusBarClockHook.install(lpparam.classLoader);
        } catch (Throwable t) {
            ModuleConfig.logAlways("StatusBarClockHook failed: " + t.getMessage());
        }

        // Install Quick Settings header clock seconds hook
        try {
            QsClockSecondsHook.install(lpparam.classLoader);
        } catch (Throwable t) {
            ModuleConfig.logAlways("QsClockSecondsHook failed: " + t.getMessage());
        }
    }
}
