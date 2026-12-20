package dev.SilhouetteX.AOSP.hooks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.view.View
import android.widget.ImageView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.SilhouetteX.AOSP.Prefs

object WifiGenerationHook {

    private const val WIFI_STANDARD_11BE = 8 // ScanResult.WIFI_STANDARD_11BE (Wi-Fi 7, API 33+)
    private val applyGuard = ThreadLocal.withInitial { false }

    @Volatile
    private var callbackRegistered = false

    @Volatile
    private var cachedStandardLabel: String = ""

    @Volatile
    private var lastIconTint: Int = Color.WHITE

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader

        // 1. Legacy/transition StatusBarWifiView (Android 12–14)
        hookWifiViewClass("com.android.systemui.statusbar.StatusBarWifiView", cl)

        // 2. Modern Kotlin pipeline ModernStatusBarWifiView (Android 14–17)
        hookWifiViewClass(
            "com.android.systemui.statusbar.pipeline.wifi.ui.view.ModernStatusBarWifiView",
            cl
        )

        // 3. Intercept direct ImageView drawable updates inside wifi_signal views
        //    (required because Android 14–17 WifiViewBinder updates the ImageView directly from Flows)
        XposedHelpers.findAndHookMethod(
            ImageView::class.java,
            "setImageDrawable",
            Drawable::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (applyGuard.get() == true) return
                    if (!Prefs.wifiGenerationIcons) return
                    val iv = param.thisObject as? ImageView ?: return
                    if (!isWifiSignalView(iv)) return
                    ensureCallbackRegistered(iv.context)

                    val base = param.args.getOrNull(0) as? Drawable ?: return
                    val label = resolveWifiStandardLabel(iv.context) ?: return
                    val tint = iv.imageTintList?.defaultColor ?: lastIconTint
                    param.args[0] = drawGenerationBadge(iv, base, label, tint)
                }
            }
        )

        XposedHelpers.findAndHookMethod(
            ImageView::class.java,
            "setImageResource",
            Int::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (applyGuard.get() == true) return
                    if (!Prefs.wifiGenerationIcons) return
                    val iv = param.thisObject as? ImageView ?: return
                    if (!isWifiSignalView(iv)) return
                    ensureCallbackRegistered(iv.context)
                    reapplyBadge(iv)
                }
            }
        )
    }

    private fun hookWifiViewClass(className: String, cl: ClassLoader) {
        val wifiViewClass = XposedHelpers.findClassIfExists(className, cl) ?: return
        val hookMethods = arrayOf("updateState", "onDarkChanged", "setStaticDrawableColor", "setDecorColor", "onAttachedToWindow")
        for (method in hookMethods) {
            XposedBridge.hookAllMethods(
                wifiViewClass,
                method,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!Prefs.wifiGenerationIcons) return
                        val view = param.thisObject as? View ?: return
                        ensureCallbackRegistered(view.context)
                        if (method == "onDarkChanged" && param.args.size >= 3) {
                            val tint = param.args[2] as? Int
                            if (tint != null) lastIconTint = tint
                        } else if (method == "setStaticDrawableColor" && param.args.isNotEmpty()) {
                            val tint = param.args[0] as? Int
                            if (tint != null) lastIconTint = tint
                        }
                        val iconId = view.resources.getIdentifier("wifi_signal", "id", view.context.packageName)
                        val iv = if (iconId != 0) view.findViewById<ImageView>(iconId) else null
                        if (iv != null) reapplyBadge(iv)
                    }
                }
            )
        }
    }

    private fun isWifiSignalView(iv: ImageView): Boolean {
        val id = iv.id
        if (id == View.NO_ID) return false
        return try {
            iv.resources.getResourceEntryName(id) == "wifi_signal"
        } catch (_: Throwable) {
            false
        }
    }

    private fun ensureCallbackRegistered(context: Context) {
        if (callbackRegistered) return
        callbackRegistered = true
        try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()

            val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val info = caps.transportInfo as? WifiInfo ?: return
                    cachedStandardLabel = mapWifiStandard(info)
                    Prefs.log("WifiGen", "Updated standard via NetworkCallback: $cachedStandardLabel")
                }

                override fun onLost(network: Network) {
                    cachedStandardLabel = ""
                }
            }
            cm.registerNetworkCallback(request, callback)

            // Seed initial value immediately without using deprecated WifiManager.connectionInfo
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            val initialInfo = activeCaps?.transportInfo as? WifiInfo
            if (initialInfo != null) {
                cachedStandardLabel = mapWifiStandard(initialInfo)
            }
        } catch (t: Throwable) {
            callbackRegistered = false
            Prefs.log("WifiGen", "NetworkCallback registration failed: ${t.message}")
        }
    }

    private fun resolveWifiStandardLabel(context: Context): String? {
        if (cachedStandardLabel.isNotEmpty()) return cachedStandardLabel
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return null
            val info = caps.transportInfo as? WifiInfo ?: return null
            val label = mapWifiStandard(info)
            if (label.isNotEmpty()) cachedStandardLabel = label
            label.ifEmpty { null }
        } catch (_: Throwable) {
            null
        }
    }

    private fun mapWifiStandard(info: WifiInfo): String {
        return when (info.wifiStandard) {
            ScanResult.WIFI_STANDARD_11N -> "4"
            ScanResult.WIFI_STANDARD_11AC -> "5"
            ScanResult.WIFI_STANDARD_11AX -> if (info.frequency >= 5925) "6E" else "6"
            WIFI_STANDARD_11BE -> "7"
            else -> ""
        }
    }

    private fun reapplyBadge(iv: ImageView) {
        val base = iv.drawable ?: return
        val label = resolveWifiStandardLabel(iv.context) ?: return
        val tint = iv.imageTintList?.defaultColor ?: lastIconTint
        try {
            applyGuard.set(true)
            iv.setImageDrawable(drawGenerationBadge(iv, base, label, tint))
        } finally {
            applyGuard.set(false)
        }
    }

    private fun drawGenerationBadge(
        view: ImageView,
        base: Drawable,
        label: String,
        tintColor: Int
    ): Drawable {
        val w = base.intrinsicWidth.coerceAtLeast(36)
        val h = base.intrinsicHeight.coerceAtLeast(36)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        base.setBounds(0, 0, w, h)
        base.draw(canvas)

        val textSize = if (label.length > 1) h * 0.34f else h * 0.42f
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            this.textSize = textSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }

        val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        val textWidth = textPaint.measureText(label)
        val pad = w * 0.04f
        canvas.drawRoundRect(
            w - textWidth - pad * 2f,
            0f,
            w.toFloat(),
            textSize + pad * 2f,
            4f,
            4f,
            clearPaint
        )

        canvas.drawText(label, w - pad, textSize + pad * 0.5f, textPaint)
        return BitmapDrawable(view.resources, bitmap)
    }
}
