package dev.SilhouetteX.AOSP

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.SilhouetteX.AOSP.hooks.LegacyIconHook
import dev.SilhouetteX.AOSP.hooks.NotificationIconHook
import dev.SilhouetteX.AOSP.hooks.StatusBarClockHook
import dev.SilhouetteX.AOSP.hooks.StatusBarPrivacyPaddingHook
import dev.SilhouetteX.AOSP.hooks.WifiGenerationHook

class MainHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        Prefs.reload()

        when (lpparam.packageName) {
            "com.android.systemui" -> {
                XposedBridge.log("[SilhouetteX] Hooking SystemUI")
                NotificationIconHook.install(lpparam)
                StatusBarClockHook.install(lpparam)
                StatusBarPrivacyPaddingHook.install(lpparam)
                WifiGenerationHook.install(lpparam)
                LegacyIconHook.installForRecents(lpparam)
            }

            "android" -> {
                XposedBridge.log("[SilhouetteX] Hooking android (system_server)")
                LegacyIconHook.installForFramework(lpparam)
            }

            "dev.SilhouetteX.AOSP" -> {
                // Do not hook module UI itself
            }

            else -> {
                // Attach to ANY launcher checked in LSPosed scope (Launcher3, Trebuchet, Pixel, Nova, Lawnchair, OEM)
                XposedBridge.log("[SilhouetteX] Attached legacy icon hooks to launcher: ${lpparam.packageName}")
                LegacyIconHook.installForLauncher(lpparam)
            }
        }
    }
}
