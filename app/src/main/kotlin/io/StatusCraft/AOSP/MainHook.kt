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
        safeInstall("NotificationIconHook") { NotificationIconHook.install(lpparam) }
        safeInstall("StatusBarClockHook") { StatusBarClockHook.install(lpparam) }
        safeInstall("StatusBarPrivacyPaddingHook") { StatusBarPrivacyPaddingHook.install(lpparam) }
        safeInstall("WifiGenerationHook") { WifiGenerationHook.install(lpparam) }
    }

    private fun safeInstall(name: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            XposedBridge.log("[StatusCraft][$name] Failed to install: ${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
