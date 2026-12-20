package io.StatusCraft.AOSP

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.StatusCraft.AOSP.hooks.NotificationIconHook
import io.StatusCraft.AOSP.hooks.StatusBarClockHook
import io.StatusCraft.AOSP.hooks.StatusBarPrivacyPaddingHook
import io.StatusCraft.AOSP.hooks.WifiGenerationHook

class MainHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "com.android.systemui") return

        Prefs.reload()
        XposedBridge.log("[StatusCraft] Hooking com.android.systemui")
        NotificationIconHook.install(lpparam)
        StatusBarClockHook.install(lpparam)
        StatusBarPrivacyPaddingHook.install(lpparam)
        WifiGenerationHook.install(lpparam)
    }
}
