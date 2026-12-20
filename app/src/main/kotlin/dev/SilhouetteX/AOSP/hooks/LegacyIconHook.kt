package dev.SilhouetteX.AOSP.hooks

import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.PackageItemInfo
import android.content.pm.PackageManager
import android.content.res.AssetManager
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

    private val legacyCache = ConcurrentHashMap<String, Drawable?>()
    private val sentinelNull = ColorDrawable(Color.TRANSPARENT)
    private val stripGuard = ThreadLocal.withInitial { false }

    // Tracks extracted transparent BitmapDrawables so Launcher3 never re-wraps them
    private const val EXTRACTED_DPI_SIZE = 192

    @Volatile
    private var adaptiveHooksInstalled = false

    fun installForFramework(lpparam: XC_LoadPackage.LoadPackageParam) {
        hookPackageItemInfo()
    }

    fun installForLauncher(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookAdaptiveIconDrawableOnce()
        hookLauncherActivityInfo()
        hookPackageItemInfo()
        hookIconProvider(cl)
        hookBaseIconFactory(cl)
        hookShadowGenerator(cl)
    }

    fun installForRecents(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookAdaptiveIconDrawableOnce()
        hookLauncherActivityInfo()
        hookPackageItemInfo()
        hookBaseIconFactory(cl)
        hookShadowGenerator(cl)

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
                        val d = param.args.getOrNull(0) as? Drawable ?: return
                        if (d is AdaptiveIconDrawable && Prefs.transparentAdaptiveBackground) {
                            param.args[0] = extractTransparentForeground(null, d)
                        }
                    }
                }
            )
        }
    }

    /**
     * Launcher3 / Pixel Launcher loads most app icons through LauncherActivityInfo.getIcon(dpi)
     * and getBadgedIcon(dpi) rather than PackageItemInfo.loadUnbadgedIcon().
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
                            val lai = param.thisObject as? LauncherActivityInfo ?: return
                            val info = lai.activityInfo ?: return
                            val current = param.result as? Drawable ?: return

                            if (Prefs.forceLegacyLauncherRecents) {
                                val pm = try {
                                    XposedHelpers.getObjectField(lai, "mPm") as? PackageManager
                                } catch (_: Throwable) {
                                    null
                                } ?: return
                                val resId = if (info.icon != 0) info.icon else info.applicationInfo.icon
                                if (resId != 0) {
                                    val legacy = loadLegacyDrawable(pm, info.applicationInfo, resId)
                                    if (legacy != null) {
                                        param.result = legacy
                                        Prefs.log("LegacyIcon", "Loaded legacy icon for ${info.packageName}")
                                        return
                                    }
                                }
                            }

                            if (Prefs.transparentAdaptiveBackground && current is AdaptiveIconDrawable) {
                                param.result = extractTransparentForeground(null, current)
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
                    val result = param.result as? Drawable ?: return
                    if (Prefs.transparentAdaptiveBackground && result is AdaptiveIconDrawable) {
                        param.result = extractTransparentForeground(null, result)
                    }
                }
            }
        )
    }

    /**
     * Prevents Launcher3 BaseIconFactory from:
     *  1. Wrapping flat legacy icons into a white circle/squircle
     *  2. Rendering AdaptiveIconDrawable's black mLayersBitmap background
     *  3. Filling wrapper background color behind transparent silhouettes
     */
    private fun hookBaseIconFactory(cl: ClassLoader) {
        val factoryClass = XposedHelpers.findClassIfExists(
            "com.android.launcher3.icons.BaseIconFactory", cl
        ) ?: return

        XposedBridge.hookAllMethods(
            factoryClass,
            "setWrapperBackgroundColor",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (Prefs.transparentAdaptiveBackground || Prefs.stripForcedLegacyWrapper) {
                        param.args[0] = Color.TRANSPARENT
                    }
                }
            }
        )

        XposedBridge.hookAllMethods(
            factoryClass,
            "normalizeAndWrapToAdaptiveIcon",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val originalIcon = param.args.getOrNull(0) as? Drawable ?: return
                    val scaleArr = param.args.getOrNull(2) as? FloatArray

                    if (originalIcon !is AdaptiveIconDrawable) {
                        // Bypass white/dark wrapper circle if stripForcedLegacyWrapper OR transparentAdaptiveBackground is enabled
                        if (Prefs.stripForcedLegacyWrapper || Prefs.transparentAdaptiveBackground) {
                            if (scaleArr != null && scaleArr.isNotEmpty()) {
                                scaleArr[0] = 1.0f
                            }
                            param.result = originalIcon
                        }
                        return
                    }

                    // Extract foreground into a plain ARGB_8888 BitmapDrawable (NOT AdaptiveIconDrawable!)
                    // so neither Android's mask bitmap nor Launcher3 draws a dark/black backing circle.
                    if (Prefs.transparentAdaptiveBackground) {
                        if (scaleArr != null && scaleArr.isNotEmpty()) {
                            scaleArr[0] = 1.0f
                        }
                        param.result = extractTransparentForeground(null, originalIcon)
                    }
                }
            }
        )

        val bitmapMethods = arrayOf("drawIconBitmap", "createIconBitmap", "createBadgedIconBitmap")
        for (method in bitmapMethods) {
            XposedBridge.hookAllMethods(
                factoryClass,
                method,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!Prefs.transparentAdaptiveBackground) return
                        for (i in param.args.indices) {
                            val d = param.args[i] as? AdaptiveIconDrawable ?: continue
                            param.args[i] = extractTransparentForeground(null, d)
                        }
                        // Ensure wrapper background field stays transparent
                        try {
                            XposedHelpers.setIntField(param.thisObject, "mWrapperBackgroundColor", Color.TRANSPARENT)
                        } catch (_: Throwable) {
                            // Ignore if field renamed
                        }
                    }
                }
            )
        }
    }

    /**
     * Suppresses Launcher3's circular drop-shadow plate which appears as a dark halo/background
     * underneath transparent silhouette icons.
     */
    private fun hookShadowGenerator(cl: ClassLoader) {
        val shadowClass = XposedHelpers.findClassIfExists(
            "com.android.launcher3.icons.ShadowGenerator", cl
        ) ?: return

        val methods = arrayOf("addPathShadow", "drawShadow", "recreateIcon")
        for (method in methods) {
            XposedBridge.hookAllMethods(
                shadowClass,
                method,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!Prefs.transparentAdaptiveBackground) return
                        if (method == "recreateIcon" && param.args.isNotEmpty() && param.args[0] is Bitmap) {
                            // Return original transparent bitmap without baking a dark circle shadow underneath
                            param.result = param.args[0]
                        } else if (method == "addPathShadow" || method == "drawShadow") {
                            param.result = null
                        }
                    }
                }
            )
        }
    }

    /**
     * Safety net on AdaptiveIconDrawable.getBackground() — never freezes inside Zygote
     * so toggling transparentAdaptiveBackground OFF immediately restores normal icons.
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
                        if (stripGuard.get() == true) return
                        if (!Prefs.transparentAdaptiveBackground) return
                        param.result = ColorDrawable(Color.TRANSPARENT)
                    }
                }
            )
        } catch (t: Throwable) {
            Prefs.log("LegacyIcon", "getBackground hook skipped: ${t.message}")
        }
    }

    private fun hookPackageItemInfo() {
        XposedBridge.hookAllMethods(
            PackageItemInfo::class.java,
            "loadUnbadgedIcon",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val info = param.thisObject as? PackageItemInfo ?: return
                    val pm = param.args.getOrNull(0) as? PackageManager ?: return
                    val current = param.result as? Drawable ?: return

                    if (Prefs.forceLegacyLauncherRecents && info.icon != 0 && current is AdaptiveIconDrawable) {
                        val appInfo = try {
                            pm.getApplicationInfo(info.packageName, 0)
                        } catch (_: Throwable) {
                            null
                        }
                        if (appInfo != null) {
                            val legacy = loadLegacyDrawable(pm, appInfo, info.icon)
                            if (legacy != null) {
                                param.result = legacy
                                return
                            }
                        }
                    }

                    if (Prefs.transparentAdaptiveBackground && current is AdaptiveIconDrawable) {
                        param.result = extractTransparentForeground(null, current)
                    }
                }
            }
        )
    }

    /**
     * Real legacy icon loader that ACTUALLY bypasses mipmap-anydpi-v26 on Android 12–17:
     *  1. Direct APK Zip lookup for res/mipmap-{xxxhdpi..mdpi}{-v4}/<name>.(png|webp)
     *  2. Fallback: API-25 AssetManager.setConfiguration(..., majorVersion=25) so Android's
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
            return if (cached === sentinelNull) null else cached.constantState?.newDrawable()?.mutate() ?: cached
        }

        val appRes = try {
            pm.getResourcesForApplication(appInfo)
        } catch (_: Throwable) {
            null
        }

        // Strategy 1: Direct APK zip scan (immune to anydpi-v26 qualifier precedence)
        val fromZip = appRes?.let { loadLegacyFromApkZip(it, appInfo, resId) }
        if (fromZip != null) {
            legacyCache[cacheKey] = fromZip
            return fromZip
        }

        // Strategy 2: Force AssetManager SDK version = 25 (Android 7.1, pre-adaptive icons)
        val fromApi25 = loadLegacyViaApi25AssetManager(appInfo, resId)
        legacyCache[cacheKey] = fromApi25 ?: sentinelNull
        return fromApi25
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

        val candidates = listOf(
            "res/mipmap-xxxhdpi-v4/$entryName.png",
            "res/mipmap-xxxhdpi-v4/$entryName.webp",
            "res/mipmap-xxxhdpi/$entryName.png",
            "res/mipmap-xxxhdpi/$entryName.webp",
            "res/mipmap-xxhdpi-v4/$entryName.png",
            "res/mipmap-xxhdpi-v4/$entryName.webp",
            "res/mipmap-xxhdpi/$entryName.png",
            "res/mipmap-xxhdpi/$entryName.webp",
            "res/mipmap-xhdpi-v4/$entryName.png",
            "res/mipmap-xhdpi-v4/$entryName.webp",
            "res/mipmap-xhdpi/$entryName.png",
            "res/mipmap-xhdpi/$entryName.webp",
            "res/mipmap-hdpi-v4/$entryName.png",
            "res/mipmap-hdpi-v4/$entryName.webp",
            "res/mipmap-hdpi/$entryName.png",
            "res/mipmap-hdpi/$entryName.webp",
            "res/mipmap-mdpi-v4/$entryName.png",
            "res/mipmap-mdpi-v4/$entryName.webp",
            "res/mipmap-mdpi/$entryName.png",
            "res/mipmap-mdpi/$entryName.webp",
            "res/drawable-xxxhdpi-v4/$entryName.png",
            "res/drawable-xxhdpi-v4/$entryName.png",
            "res/drawable-xhdpi-v4/$entryName.png",
            "res/drawable-hdpi-v4/$entryName.png"
        )

        for (apkPath in apkPaths) {
            try {
                ZipFile(apkPath).use { zip ->
                    for (candidate in candidates) {
                        val entry = zip.getEntry(candidate) ?: continue
                        zip.getInputStream(entry).use { input ->
                            val bmp = BitmapFactory.decodeStream(input)
                            if (bmp != null) {
                                return BitmapDrawable(res, bmp)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Skip unreadable split APKs
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun loadLegacyViaApi25AssetManager(
        appInfo: ApplicationInfo,
        resId: Int
    ): Drawable? {
        return try {
            val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
            val addPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
            appInfo.sourceDir?.let { addPath.invoke(am, it) }
            appInfo.splitSourceDirs?.forEach { addPath.invoke(am, it) }

            // Invoke AssetManager.setConfiguration with sdkVersion = 25 (bypasses -v26 adaptive XMLs)
            val setConfig = AssetManager::class.java.methods.firstOrNull {
                it.name == "setConfiguration" && it.parameterTypes.size >= 17
            }
            if (setConfig != null) {
                val pTypes = setConfig.parameterTypes
                val args = arrayOfNulls<Any>(pTypes.size)
                for (i in pTypes.indices) {
                    args[i] = when {
                        pTypes[i] == String::class.java -> null
                        pTypes[i] == Int::class.javaPrimitiveType -> 0
                        else -> null
                    }
                }
                // Set density = 640 (xxxhdpi) at index 5 and sdkVersion/majorVersion = 25 at last Int parameter
                args[5] = 640
                val lastIntIndex = pTypes.indexOfLast { it == Int::class.javaPrimitiveType }
                if (lastIntIndex >= 0) args[lastIntIndex] = 25
                setConfig.invoke(am, *args)
            }

            val metrics = DisplayMetrics().apply {
                densityDpi = DisplayMetrics.DENSITY_XXXHIGH
                density = 4f
            }
            val legacyRes = Resources(am, metrics, null)
            val d = legacyRes.getDrawableForDensity(resId, DisplayMetrics.DENSITY_XXXHIGH, null)
            if (d != null && d !is AdaptiveIconDrawable) d else null
        } catch (t: Throwable) {
            Prefs.log("LegacyIcon", "API-25 AssetManager fallback failed for ${appInfo.packageName}: ${t.message}")
            null
        }
    }

    /**
     * Extracts ONLY the foreground layer of an AdaptiveIconDrawable onto a genuinely
     * transparent ARGB_8888 BitmapDrawable (NOT an AdaptiveIconDrawable!), eliminating
     * Android's opaque black mLayersBitmap and Launcher3's adaptive circle backing.
     * Zooms from the 108dp adaptive canvas to the central 72dp safe artwork zone (1.5x).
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

            val size = EXTRACTED_DPI_SIZE
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.TRANSPARENT)

            val canvas = Canvas(bmp)
            // Adaptive foreground is 108dp with artwork centered inside 72dp (18dp margin each side = 0.25 * 72dp)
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
