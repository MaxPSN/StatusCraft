package dev.SilhouetteX.AOSP

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.SilhouetteX.AOSP.hooks.LegacyIconHook
import dev.SilhouetteX.AOSP.hooks.NotificationIconHook
import dev.SilhouetteX.AOSP.hooks.StatusBarClockHook
import dev.SilhouetteX.AOSP.hooks.StatusBarPrivacyPaddingHook
import dev.SilhouetteX.AOSP.hooks.WifiGenerationHook

class MainHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        // Reload preferences per-process after CE storage is available (fixes stuck-on toggles)
        Prefs.reload()

        when (lpparam.packageName) {
            "com.android.systemui" -> {
                Prefs.log("Main", "Hooking SystemUI")
                NotificationIconHook.install(lpparam)
                StatusBarClockHook.install(lpparam)
                StatusBarPrivacyPaddingHook.install(lpparam)
                WifiGenerationHook.install(lpparam)
                LegacyIconHook.installForRecents(lpparam)
            }

            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher" -> {
                Prefs.log("Main", "Hooking Launcher: ${lpparam.packageName}")
                LegacyIconHook.installForLauncher(lpparam)
            }

            "android" -> {
                Prefs.log("Main", "Hooking system_server framework icon resolution")
                LegacyIconHook.installForFramework(lpparam)
            }
        }
    }
}
