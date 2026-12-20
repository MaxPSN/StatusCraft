package dev.SilhouetteX.AOSP.hooks

import android.app.AndroidAppHelper
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.PackageItemInfo
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.SilhouetteX.AOSP.Prefs
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

object LegacyIconHook {

    /**
     * Marker subclass so BaseIconFactory only unwraps genuine legacy PNGs loaded by us
     * and leaves blacklisted / adaptive-only apps 100% untouched for the launcher's own settings.
     */
    private class LegacyIconDrawable(res: Resources, bitmap: Bitmap) : BitmapDrawable(res, bitmap)

    private val legacyCache = ConcurrentHashMap<String, Drawable>()
    private val sentinelMissing = ColorDrawable(Color.TRANSPARENT)
    private val stripGuard = ThreadLocal.withInitial { false }

    @Volatile
    private var lastToggleState: Boolean? = null

    fun installForFramework(lpparam: XC_LoadPackage.LoadPackageParam) {
        hookPackageItemInfo()
    }

    fun installForLauncher(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookLauncherActivityInfo()
        hookPackageItemInfo()
        hookIconProvider(cl)
        hookBaseIconFactory(cl)
    }

    fun installForRecents(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookLauncherActivityInfo()
        hookPackageItemInfo()
        hookBaseIconFactory(cl)
    }

    private fun resolvePackageManager(fallback: PackageManager? = null): PackageManager? {
        if (fallback != null) return fallback
        return try {
            AndroidAppHelper.currentApplication()?.packageManager
        } catch (_: Throwable) {
            null
        }
    }

    private fun checkCacheReset() {
        val enabled = Prefs.forceLegacyLauncherRecents
        if (lastToggleState != null && lastToggleState != enabled) {
            legacyCache.clear()
        }
        lastToggleState = enabled
    }

    /**
     * Primary icon entry point on Android 12–17 Launcher3 & Pixel Launcher.
     * Uses AndroidAppHelper.currentApplication().packageManager (fixes missing mPm field on API 34+).
     */
    private fun hookLauncherActivityInfo() {
        val methods = arrayOf("getIcon", "getBadgedIcon")
        for (method in methods) {
            try {
                XposedBridge.hookAllMethods(
                    LauncherActivityInfo::class.java,
                    method,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            checkCacheReset()
                            if (!Prefs.forceLegacyLauncherRecents) return

                            val lai = param.thisObject as? LauncherActivityInfo ?: return
                            val info: ActivityInfo = lai.activityInfo ?: return
                            if (Prefs.isBlacklisted(info.packageName)) {
                                Prefs.log("LegacyIcon", "BLACKLIST skip: ${info.packageName}")
                                return
                            }

                            val current = param.result as? Drawable ?: return
                            if (current !is AdaptiveIconDrawable) return

                            val pm = resolvePackageManager() ?: return
                            val resId = if (info.icon != 0) info.icon else info.applicationInfo.icon
                            if (resId == 0) return

                            val legacy = loadLegacyDrawable(pm, info.applicationInfo, resId)
                            if (legacy != null) {
                                param.result = legacy
                            }
                        }
                    }
                )
            } catch (t: Throwable) {
                Prefs.log("LegacyIcon", "LauncherActivityInfo.$method hook skipped: ${t.message}")
            }
        }
    }

    private fun hookIconProvider(cl: ClassLoader) {
        val iconProvider = XposedHelpers.findClassIfExists(
            "com.android.launcher3.icons.IconProvider", cl
        ) ?: return

        XposedBridge.hookAllMethods(
            iconProvider,
            "getIcon",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    checkCacheReset()
                    if (!Prefs.forceLegacyLauncherRecents) return
                    val result = param.result as? Drawable ?: return
                    if (result !is AdaptiveIconDrawable) return

                    // Resolve PackageItemInfo / ActivityInfo / ComponentName from arguments
                    val firstArg = param.args.getOrNull(0) ?: return
                    val pkgInfo = firstArg as? PackageItemInfo
                    val pkgName = pkgInfo?.packageName ?: return
                    if (Prefs.isBlacklisted(pkgName)) return

                    val pm = resolvePackageManager() ?: return
                    val appInfo = try {
                        pm.getApplicationInfo(pkgName, 0)
                    } catch (_: Throwable) {
                        return
                    }
                    val resId = if (pkgInfo.icon != 0) pkgInfo.icon else appInfo.icon
                    if (resId == 0) return

                    val legacy = loadLegacyDrawable(pm, appInfo, resId)
                    if (legacy != null) {
                        param.result = legacy
                    }
                }
            }
        )
    }

    private fun hookPackageItemInfo() {
        XposedBridge.hookAllMethods(
            PackageItemInfo::class.java,
            "loadUnbadgedIcon",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    checkCacheReset()
                    if (!Prefs.forceLegacyLauncherRecents) return

                    val info = param.thisObject as? PackageItemInfo ?: return
                    if (Prefs.isBlacklisted(info.packageName)) return

                    val current = param.result as? Drawable ?: return
                    if (current !is AdaptiveIconDrawable) return

                    val pm = resolvePackageManager(param.args.getOrNull(0) as? PackageManager) ?: return
                    val appInfo = try {
                        pm.getApplicationInfo(info.packageName, 0)
                    } catch (_: Throwable) {
                        return
                    }
                    val resId = if (info.icon != 0) info.icon else appInfo.icon
                    if (resId == 0) return

                    val legacy = loadLegacyDrawable(pm, appInfo, resId)
                    if (legacy != null) {
                        param.result = legacy
                    }
                }
            }
        )
    }

    /**
     * ONLY unwraps drawables we loaded ourselves (LegacyIconDrawable) so the launcher never
     * stuffs our legacy PNG into a white circle wrapper. Blacklisted / adaptive-only apps pass
     * straight through so all of your launcher's native adaptive icon settings keep working.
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
                    if (!Prefs.forceLegacyLauncherRecents) return
                    val originalIcon = param.args.getOrNull(0) as? Drawable ?: return
                    if (originalIcon is LegacyIconDrawable) {
                        val scaleArr = param.args.getOrNull(2) as? FloatArray
                        if (scaleArr != null && scaleArr.isNotEmpty()) {
                            scaleArr[0] = 1.0f
                        }
                        param.result = originalIcon
                    }
                }
            }
        )
    }

    /**
     * Forces loading a raw non-adaptive PNG/WebP icon (just like Nova Launcher 6 on Android 9–13):
     *  1. Direct APK Zip lookup across base + split APKs (immune to mipmap-anydpi-v26)
     *  2. Fallback: API-25 AssetManager.setConfiguration(..., majorVersion = 25) so Android's
     *     native resource matcher skips all -v26 adaptive XMLs even in R8-obfuscated APKs.
     */
    fun loadLegacyDrawable(
        pm: PackageManager,
        appInfo: ApplicationInfo,
        resId: Int
    ): Drawable? {
        val cacheKey = "${appInfo.packageName}:$resId"
        val cached = legacyCache[cacheKey]
        if (cached != null) {
            return if (cached === sentinelMissing) null else cached.constantState?.newDrawable()?.mutate() ?: cached
        }

        val appRes = try {
            pm.getResourcesForApplication(appInfo)
        } catch (_: Throwable) {
            null
        }

        // Strategy 1: Direct APK Zip entry lookup (checks base + split_config APKs)
        val fromZip = appRes?.let { loadLegacyFromApkZip(it, appInfo, resId) }
        if (fromZip != null) {
            legacyCache[cacheKey] = fromZip
            Prefs.log("LegacyIcon", "${appInfo.packageName} -> ZIP")
            return fromZip
        }

        // Strategy 2: Force AssetManager SDK version = 25 (Android 7.1, pre-adaptive icons)
        val fromApi25 = loadLegacyViaApi25AssetManager(appRes, appInfo, resId)
        if (fromApi25 != null) {
            legacyCache[cacheKey] = fromApi25
            Prefs.log("LegacyIcon", "${appInfo.packageName} -> API25")
            return fromApi25
        }

        legacyCache[cacheKey] = sentinelMissing
        Prefs.log("LegacyIcon", "${appInfo.packageName} -> NO LEGACY PNG FOUND (fallback adaptive)")
        return null
    }

    private fun loadLegacyFromApkZip(
        res: Resources,
        appInfo: ApplicationInfo,
        resId: Int
    ): Drawable? {
        val entryName = try {
            res.getResourceEntryName(resId)
        } catch (_: Throwable) {
            return null
        }

        val apkPaths = buildList {
            appInfo.sourceDir?.let { add(it) }
            appInfo.splitSourceDirs?.forEach { add(it) }
        }

        val folders = listOf(
            "res/mipmap-xxxhdpi-v4",
            "res/mipmap-xxxhdpi",
            "res/mipmap-xxhdpi-v4",
            "res/mipmap-xxhdpi",
            "res/mipmap-xhdpi-v4",
            "res/mipmap-xhdpi",
            "res/mipmap-hdpi-v4",
            "res/mipmap-hdpi",
            "res/mipmap-mdpi-v4",
            "res/mipmap-mdpi",
            "res/drawable-xxxhdpi-v4",
            "res/drawable-xxhdpi-v4",
            "res/drawable-xhdpi-v4",
            "res/drawable-hdpi-v4"
        )
        val names = listOf(entryName, "ic_launcher", "ic_launcher_round")
        val exts = listOf("png", "webp")

        for (apkPath in apkPaths) {
            try {
                ZipFile(apkPath).use { zip ->
                    for (folder in folders) {
                        for (name in names) {
                            for (ext in exts) {
                                val entry = zip.getEntry("$folder/$name.$ext") ?: continue
                                zip.getInputStream(entry).use { input ->
                                    val bmp = BitmapFactory.decodeStream(input)
                                    if (bmp != null && bmp.width >= 36 && bmp.height >= 36) {
                                        return LegacyIconDrawable(res, bmp)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Skip unreadable split APK
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun loadLegacyViaApi25AssetManager(
        appRes: Resources?,
        appInfo: ApplicationInfo,
        resId: Int
    ): Drawable? {
        return try {
            val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
            val addPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
            var addedAny = false
            appInfo.sourceDir?.let {
                val cookie = addPath.invoke(am, it) as? Int ?: 0
                if (cookie != 0) addedAny = true
            }
            appInfo.splitSourceDirs?.forEach {
                val cookie = addPath.invoke(am, it) as? Int ?: 0
                if (cookie != 0) addedAny = true
            }
            if (!addedAny) return null

            val sysCfg: Configuration = Resources.getSystem().configuration
            val setConfig = AssetManager::class.java.methods.firstOrNull {
                it.name == "setConfiguration" && it.parameterTypes.size >= 17
            }
            if (setConfig != null) {
                val pCount = setConfig.parameterTypes.size
                val args = arrayOfNulls<Any>(pCount)
                for (i in 0 until pCount) {
                    args[i] = if (setConfig.parameterTypes[i] == String::class.java) null else 0
                }
                args[0] = sysCfg.mcc
                args[1] = sysCfg.mnc
                args[3] = sysCfg.orientation
                args[4] = sysCfg.touchscreen
                args[5] = DisplayMetrics.DENSITY_XXXHIGH // 640
                args[11] = sysCfg.smallestScreenWidthDp
                args[12] = sysCfg.screenWidthDp
                args[13] = sysCfg.screenHeightDp
                args[14] = sysCfg.screenLayout
                args[15] = sysCfg.uiMode
                args[16] = sysCfg.colorMode
                // API 34+ adds grammaticalGender at index 17 and majorVersion (SDK) at index 18;
                // API 31-33 has majorVersion at index 17.
                val sdkParamIndex = setConfig.parameterTypes.indexOfLast { it == Int::class.javaPrimitiveType }
                if (sdkParamIndex >= 17) args[sdkParamIndex] = 25
                setConfig.invoke(am, *args)
            }

            val metrics = DisplayMetrics().apply {
                densityDpi = DisplayMetrics.DENSITY_XXXHIGH
                density = 4f
            }
            val legacyRes = Resources(am, metrics, null)
            val d = legacyRes.getDrawableForDensity(resId, DisplayMetrics.DENSITY_XXXHIGH, null)
            if (d != null && d !is AdaptiveIconDrawable) {
                val bmp = if (d is BitmapDrawable && d.bitmap != null) {
                    d.bitmap
                } else {
                    val w = d.intrinsicWidth.coerceAtLeast(192)
                    val h = d.intrinsicHeight.coerceAtLeast(192)
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
                        val c = Canvas(b)
                        d.setBounds(0, 0, w, h)
                        d.draw(c)
                    }
                }
                LegacyIconDrawable(appRes ?: Resources.getSystem(), bmp)
            } else {
                null
            }
        } catch (t: Throwable) {
            Prefs.log("LegacyIcon", "API-25 AssetManager failed for ${appInfo.packageName}: ${t.message}")
            null
        }
    }

    /**
     * Kept solely for NotificationIconHook.kt (status bar notification icons).
     * Do NOT alter — notification icons are verified working.
     */
    fun extractTransparentForeground(
        res: Resources?,
        adaptive: AdaptiveIconDrawable
    ): Drawable {
        return try {
            stripGuard.set(true)
            val fg = adaptive.foreground?.constantState?.newDrawable()?.mutate()
                ?: adaptive.foreground
                ?: return adaptive

            val size = 192
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.TRANSPARENT)

            val canvas = Canvas(bmp)
            val bleed = (size * 0.25f).toInt()
            fg.setBounds(-bleed, -bleed, size + bleed, size + bleed)
            fg.draw(canvas)

            BitmapDrawable(res ?: Resources.getSystem(), bmp)
        } catch (_: Throwable) {
            adaptive
        } finally {
            stripGuard.set(false)
        }
    }
}
