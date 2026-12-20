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
import android.util.TypedValue
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.SilhouetteX.AOSP.Prefs
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

object LegacyIconHook {

    private class LegacyIconDrawable(res: Resources, bitmap: Bitmap) : BitmapDrawable(res, bitmap)

    private val legacyCache = ConcurrentHashMap<String, Drawable>()
    private val sentinelMissing = ColorDrawable(Color.TRANSPARENT)
    private val stripGuard = ThreadLocal.withInitial { false }
    private val inLegacyLoad = ThreadLocal.withInitial { false }
    private val diagLogCount = AtomicInteger(0)

    @Volatile
    private var lastToggleState: Boolean? = null

    private fun diag(msg: String) {
        if (Prefs.debugLogging || diagLogCount.incrementAndGet() <= 12) {
            XposedBridge.log("[SilhouetteX][Legacy] $msg")
        }
    }

    fun installForFramework(lpparam: XC_LoadPackage.LoadPackageParam) {
        hookPackageItemInfo()
    }

    fun installForLauncher(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookApplicationPackageManager(cl)
        hookLauncherActivityInfo()
        hookPackageItemInfo()
        hookIconProvider(cl)
        hookBaseIconFactory(cl)
    }

    fun installForRecents(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookApplicationPackageManager(cl)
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
            diag("Toggle changed to $enabled, cleared icon cache")
        }
        lastToggleState = enabled
    }

    /**
     * Lowest-level PackageManager icon API used by Nova Launcher 6, Lawnchair,
     * Launcher3, Trebuchet, and third-party launchers.
     */
    private fun hookApplicationPackageManager(cl: ClassLoader) {
        val apmClass = XposedHelpers.findClassIfExists(
            "android.app.ApplicationPackageManager", cl
        ) ?: return

        XposedBridge.hookAllMethods(
            apmClass,
            "getDrawable",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (inLegacyLoad.get() == true) return
                    checkCacheReset()
                    if (!Prefs.forceLegacyLauncherRecents) return

                    val pkgName = param.args.getOrNull(0) as? String ?: return
                    val resId = param.args.getOrNull(1) as? Int ?: return
                    val appInfo = param.args.getOrNull(2) as? ApplicationInfo ?: return
                    if (resId == 0 || Prefs.isBlacklisted(pkgName)) return

                    val current = param.result as? Drawable ?: return
                    if (current !is AdaptiveIconDrawable) return

                    val pm = (param.thisObject as? PackageManager) ?: resolvePackageManager() ?: return
                    val legacy = loadLegacyDrawable(pm, appInfo, resId)
                    if (legacy != null) {
                        param.result = legacy
                    }
                }
            }
        )
    }

    private fun hookLauncherActivityInfo() {
        val methods = arrayOf("getIcon", "getBadgedIcon")
        for (method in methods) {
            try {
                XposedBridge.hookAllMethods(
                    LauncherActivityInfo::class.java,
                    method,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (inLegacyLoad.get() == true) return
                            checkCacheReset()
                            if (!Prefs.forceLegacyLauncherRecents) return

                            val lai = param.thisObject as? LauncherActivityInfo ?: return
                            val info: ActivityInfo = lai.activityInfo ?: return
                            if (Prefs.isBlacklisted(info.packageName)) return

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
                diag("LauncherActivityInfo.$method hook skipped: ${t.message}")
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
                    if (inLegacyLoad.get() == true) return
                    checkCacheReset()
                    if (!Prefs.forceLegacyLauncherRecents) return
                    val result = param.result as? Drawable ?: return
                    if (result !is AdaptiveIconDrawable) return

                    val pkgInfo = param.args.getOrNull(0) as? PackageItemInfo ?: return
                    if (Prefs.isBlacklisted(pkgInfo.packageName)) return

                    val pm = resolvePackageManager() ?: return
                    val appInfo = try {
                        pm.getApplicationInfo(pkgInfo.packageName, 0)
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
                    if (inLegacyLoad.get() == true) return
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

        inLegacyLoad.set(true)
        try {
            val appRes = try {
                pm.getResourcesForApplication(appInfo)
            } catch (_: Throwable) {
                null
            }

            // Strategy 1: Direct APK Zip entry lookup (checks base + split APKs)
            val fromZip = appRes?.let { loadLegacyFromApkZip(it, appInfo, resId) }
            if (fromZip != null) {
                legacyCache[cacheKey] = fromZip
                diag("${appInfo.packageName} -> ZIP OK")
                return fromZip
            }

            // Strategy 2: Direct AssetManager.getResourceValue(sdk=25) + openNonAsset
            // (NEVER wraps in Resources(am, metrics, null), which resets sdkVersion back to 0!)
            val fromArsc = loadLegacyViaDirectAssetManager(appRes, appInfo, resId)
            if (fromArsc != null) {
                legacyCache[cacheKey] = fromArsc
                diag("${appInfo.packageName} -> ARSC-API25 OK")
                return fromArsc
            }

            legacyCache[cacheKey] = sentinelMissing
            diag("${appInfo.packageName} -> NO LEGACY PNG (fallback adaptive)")
            return null
        } finally {
            inLegacyLoad.set(false)
        }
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

    /**
     * Queries libandroidfw directly using AssetManager.setConfiguration(..., sdkVersion=25)
     * followed immediately by AssetManager.getResourceValue(resId, 640, tv, true) and
     * AssetManager.openNonAsset(tv.assetCookie, path, ACCESS_BUFFER).
     * Works even on R8-obfuscated Play Store APKs (res/aB.png) without resetting sdkVersion.
     */
    private fun loadLegacyViaDirectAssetManager(
        appRes: Resources?,
        appInfo: ApplicationInfo,
        resId: Int
    ): Drawable? {
        val am: AssetManager = try {
            AssetManager::class.java.getDeclaredConstructor().newInstance()
        } catch (t: Throwable) {
            diag("AssetManager ctor failed: ${t.message}")
            return null
        }

        return try {
            val addPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
            var addedAny = false
            appInfo.sourceDir?.let {
                if (((addPath.invoke(am, it) as? Int) ?: 0) != 0) addedAny = true
            }
            appInfo.splitSourceDirs?.forEach {
                if (((addPath.invoke(am, it) as? Int) ?: 0) != 0) addedAny = true
            }
            if (!addedAny) return null

            val sysCfg: Configuration = Resources.getSystem().configuration
            val setConfig = AssetManager::class.java.methods.firstOrNull {
                it.name == "setConfiguration" && it.parameterTypes.size >= 17
            } ?: run {
                diag("AssetManager.setConfiguration not found")
                return null
            }

            val pTypes = setConfig.parameterTypes
            val args = arrayOfNulls<Any>(pTypes.size)
            for (i in pTypes.indices) {
                args[i] = if (pTypes[i] == String::class.java) null else 0
            }
            args[0] = sysCfg.mcc
            args[1] = sysCfg.mnc
            args[3] = sysCfg.orientation
            args[4] = sysCfg.touchscreen
            args[5] = DisplayMetrics.DENSITY_XXXHIGH
            args[11] = sysCfg.smallestScreenWidthDp
            args[12] = sysCfg.screenWidthDp
            args[13] = sysCfg.screenHeightDp
            args[14] = sysCfg.screenLayout
            args[15] = sysCfg.uiMode
            args[16] = sysCfg.colorMode
            // Last Int param is majorVersion (SDK): index 17 on API 31–33, index 18 on API 34+
            val sdkIdx = pTypes.indexOfLast { it == Int::class.javaPrimitiveType }
            if (sdkIdx >= 17) args[sdkIdx] = 25
            setConfig.invoke(am, *args)

            val getResVal = AssetManager::class.java.getDeclaredMethod(
                "getResourceValue",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                TypedValue::class.java,
                Boolean::class.javaPrimitiveType
            ).apply { isAccessible = true }

            val tv = TypedValue()
            val found = getResVal.invoke(am, resId, DisplayMetrics.DENSITY_XXXHIGH, tv, true) as? Boolean ?: false
            val resolvedPath = tv.string?.toString().orEmpty()
            if (!found || resolvedPath.isEmpty()) return null

            if (resolvedPath.endsWith(".xml", ignoreCase = true)) {
                diag("${appInfo.packageName} ARSC resolved XML: $resolvedPath")
                return null
            }

            val openNonAsset = AssetManager::class.java.getMethod(
                "openNonAsset",
                Int::class.javaPrimitiveType,
                String::class.java,
                Int::class.javaPrimitiveType
            )
            val stream = openNonAsset.invoke(am, tv.assetCookie, resolvedPath, AssetManager.ACCESS_BUFFER) as? java.io.InputStream
                ?: return null
            stream.use { input ->
                val bmp = BitmapFactory.decodeStream(input)
                if (bmp != null && bmp.width >= 36 && bmp.height >= 36) {
                    LegacyIconDrawable(appRes ?: Resources.getSystem(), bmp)
                } else {
                    null
                }
            }
        } catch (t: Throwable) {
            diag("${appInfo.packageName} ARSC-API25 error: ${t.javaClass.simpleName}: ${t.message}")
            null
        } finally {
            try { am.close() } catch (_: Throwable) {}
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
