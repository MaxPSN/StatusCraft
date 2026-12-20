package dev.SilhouetteX.AOSP.hooks

import android.content.pm.PackageItemInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.SilhouetteX.AOSP.Prefs

object LegacyIconHook {

    private const val BACKGROUND_LAYER_INDEX = 0
    private val stripAdaptiveBgGuard = ThreadLocal.withInitial { false }

    @Volatile
    private var adaptiveHooksInstalled = false

    fun installForFramework(lpparam: XC_LoadPackage.LoadPackageParam) {
        hookPackageItemInfo()
    }

    fun installForLauncher(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookAdaptiveIconDrawableOnce()
        hookBaseIconFactory(cl)
        hookLauncherIcons(cl)
        hookPackageItemInfo()
    }

    fun installForRecents(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookAdaptiveIconDrawableOnce()
        hookPackageItemInfo()

        val taskIconCache = XposedHelpers.findClassIfExists(
            "com.android.quickstep.TaskIconCache", cl
        ) ?: XposedHelpers.findClassIfExists(
            "com.android.systemui.shared.recents.model.Task", cl
        )

        if (taskIconCache != null) {
            XposedBridge.hookAllMethods(
                taskIconCache,
                "getBitmapInfo",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!Prefs.transparentAdaptiveBackground) return
                        val d = param.args.getOrNull(0) as? Drawable ?: return
                        if (d is AdaptiveIconDrawable) {
                            param.args[0] = stripBackgroundLayer(d)
                        }
                    }
                }
            )
        }
    }

    /**
     * Installed per-process (not frozen inside Zygote) so XSharedPreferences toggles
     * take effect immediately when toggled ON or OFF.
     */
    private fun hookAdaptiveIconDrawableOnce() {
        if (adaptiveHooksInstalled) return
        adaptiveHooksInstalled = true

        try {
            XposedBridge.hookAllMethods(
                AdaptiveIconDrawable::class.java,
                "getBackground",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (stripAdaptiveBgGuard.get() == true) return
                        if (!Prefs.transparentAdaptiveBackground) return
                        param.result = ColorDrawable(Color.TRANSPARENT)
                    }
                }
            )
        } catch (t: Throwable) {
            Prefs.log("LegacyIcon", "getBackground hook skipped: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                AdaptiveIconDrawable::class.java,
                "draw",
                Canvas::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val adaptive = param.thisObject as AdaptiveIconDrawable
                        val wantTransparent = Prefs.transparentAdaptiveBackground
                        try {
                            stripAdaptiveBgGuard.set(true)
                            val layerState = XposedHelpers.getObjectField(adaptive, "mLayerState")
                            val children = XposedHelpers.getObjectField(layerState, "mChildren") as? Array<*>
                            val bgChild = children?.getOrNull(BACKGROUND_LAYER_INDEX)
                            if (bgChild != null) {
                                val bgDrawable = XposedHelpers.getObjectField(bgChild, "mDrawable") as? Drawable
                                // Explicitly restore alpha = 255 when toggle is OFF so state is reversible
                                bgDrawable?.alpha = if (wantTransparent) 0 else 255
                            }
                        } catch (_: Throwable) {
                            // Ignore internal field changes on modified Android 15–17 forks
                        } finally {
                            stripAdaptiveBgGuard.set(false)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            Prefs.log("LegacyIcon", "AdaptiveIconDrawable.draw hook skipped: ${t.message}")
        }
    }

    /**
     * Prevents Launcher3 BaseIconFactory from wrapping non-adaptive legacy icons
     * inside a forced white circle/squircle ONLY when stripForcedLegacyWrapper is ON.
     */
    private fun hookBaseIconFactory(cl: ClassLoader) {
        val factoryClass = XposedHelpers.findClassIfExists(
            "com.android.launcher3.icons.BaseIconFactory", cl
        ) ?: return

        XposedBridge.hookAllMethods(
            factoryClass,
            "normalizeAndWrapToAdaptiveIcon",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val originalIcon = param.args.getOrNull(0) as? Drawable ?: return

                    if (originalIcon !is AdaptiveIconDrawable) {
                        // Legacy flat icon: ONLY bypass white circle wrapper when toggle is ON
                        if (Prefs.stripForcedLegacyWrapper) {
                            val scaleArr = param.args.getOrNull(2) as? FloatArray
                            if (scaleArr != null && scaleArr.isNotEmpty()) {
                                scaleArr[0] = 1.0f
                            }
                            param.result = originalIcon
                        }
                        return
                    }

                    // Adaptive icon: ONLY strip background when transparentAdaptiveBackground is ON
                    if (Prefs.transparentAdaptiveBackground) {
                        val scaleArr = param.args.getOrNull(2) as? FloatArray
                        if (scaleArr != null && scaleArr.isNotEmpty()) {
                            scaleArr[0] = 1.0f
                        }
                        param.result = stripBackgroundLayer(originalIcon)
                    }
                }
            }
        )

        XposedBridge.hookAllMethods(
            factoryClass,
            "drawIconBitmap",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!Prefs.transparentAdaptiveBackground) return
                    val d = param.args.getOrNull(0) as? Drawable ?: return
                    if (d is AdaptiveIconDrawable) {
                        param.args[0] = stripBackgroundLayer(d)
                    }
                }
            }
        )
    }

    private fun hookLauncherIcons(cl: ClassLoader) {
        val iconProvider = XposedHelpers.findClassIfExists(
            "com.android.launcher3.icons.IconProvider", cl
        ) ?: return

        XposedBridge.hookAllMethods(
            iconProvider,
            "getIcon",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!Prefs.transparentAdaptiveBackground) return
                    val result = param.result as? Drawable ?: return
                    if (result is AdaptiveIconDrawable) {
                        param.result = stripBackgroundLayer(result)
                    }
                }
            }
        )
    }

    private fun hookPackageItemInfo() {
        val infoClass = PackageItemInfo::class.java
        XposedBridge.hookAllMethods(
            infoClass,
            "loadUnbadgedIcon",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val info = param.thisObject as? PackageItemInfo ?: return
                    val pm = param.args.getOrNull(0) as? PackageManager ?: return
                    val current = param.result as? Drawable ?: return

                    if (Prefs.forceLegacyLauncherRecents && info.icon != 0 && current is AdaptiveIconDrawable) {
                        val legacy = loadLegacyDrawable(pm, info.packageName, info.icon)
                        if (legacy != null) {
                            param.result = legacy
                            return
                        }
                    }

                    if (Prefs.transparentAdaptiveBackground && current is AdaptiveIconDrawable) {
                        param.result = stripBackgroundLayer(current)
                    }
                }
            }
        )
    }

    @Suppress("DEPRECATION")
    private fun loadLegacyDrawable(pm: PackageManager, pkgName: String, resId: Int): Drawable? {
        return try {
            val res: Resources = pm.getResourcesForApplication(pkgName)
            val densities = intArrayOf(640, 480, 320, 240, 160)
            for (dpi in densities) {
                val value = TypedValue()
                res.getValueForDensity(resId, dpi, value, true)
                val path = value.string?.toString().orEmpty()
                if (path.endsWith(".png", true) || path.endsWith(".webp", true)) {
                    val d = res.getDrawableForDensity(resId, dpi, null)
                    if (d != null && d !is AdaptiveIconDrawable) {
                        return d
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    fun stripBackgroundLayer(drawable: AdaptiveIconDrawable): Drawable {
        if (!Prefs.transparentAdaptiveBackground) return drawable
        return try {
            stripAdaptiveBgGuard.set(true)
            val fg = drawable.foreground?.constantState?.newDrawable()?.mutate()
                ?: drawable.foreground
                ?: return drawable
            AdaptiveIconDrawable(ColorDrawable(Color.TRANSPARENT), fg)
        } finally {
            stripAdaptiveBgGuard.set(false)
        }
    }
}
