package io.StatusCraft.AOSP.hooks

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Resources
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
import android.service.quicksettings.Tile
import android.view.View
import android.widget.ImageView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.StatusCraft.AOSP.Prefs

object WifiGenerationHook {

    private const val WIFI_STANDARD_11BE = 8 // ScanResult.WIFI_STANDARD_11BE (Wi-Fi 7, API 33+)
    private const val TAG_LAST_TINT = 0x57_49_46_54
    private const val TAG_RAW_DRAWABLE = 0x57_49_46_52

    private class BadgedWifiDrawable(
        res: Resources,
        bitmap: Bitmap,
        val label: String,
        val maskColor: Int,
        val rawId: Int
    ) : BitmapDrawable(res, bitmap)

    private val applyGuard = ThreadLocal.withInitial { false }

    private val QS_HEADER_CLASS_TOKENS = arrayOf(
        "QuickStatusBarHeader",
        "ShadeHeaderView",
        "CombinedShadeHeaders",
        "QuickQSPanelHeader",
        "LargeScreenShadeHeader"
    )

    private val QS_HEADER_IDS = setOf(
        "qs_header",
        "split_shade_status_bar",
        "combined_qs_headers",
        "quick_qs_status_icons"
    )

    @Volatile
    private var callbackRegistered = false

    @Volatile
    private var cachedStandardLabel: String = ""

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
        //    AND isolate tint per view so Android 13 QS header Wi-Fi bars never turn grey/black
        XposedHelpers.findAndHookMethod(
            ImageView::class.java,
            "setImageDrawable",
            Drawable::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (applyGuard.get() == true) return
                    try {
                        val iv = param.thisObject as? ImageView ?: return
                        if (!isWifiSignalView(iv)) return

                        val inQsHeader = isInsideQsHeader(iv)
                        val forceWhiteHeader = Prefs.fixQsHeaderWifiTint && inQsHeader
                        if (forceWhiteHeader) {
                            enforceHeaderWhiteTint(iv)
                        }

                        if (!Prefs.wifiGenerationIcons) return
                        ensureCallbackRegistered(iv.context)

                        val base = param.args.getOrNull(0) as? Drawable ?: return
                        val rawBase = resolveRawDrawable(iv, base) ?: return
                        val label = resolveWifiStandardLabel(iv.context) ?: return
                        // When ImageView already has a tint/colorFilter, render a pure white alpha mask
                        // so Android tints bars & badge ONCE (prevents alpha double-tinting / light grey on white).
                        val maskColor = resolveMaskColor(iv, forceWhiteHeader)
                        val rawId = System.identityHashCode(rawBase)
                        if (base is BadgedWifiDrawable && base.label == label && base.maskColor == maskColor && base.rawId == rawId) {
                            return
                        }
                        val badged = drawGenerationBadge(
                            res = iv.resources,
                            rawBase = rawBase,
                            label = label,
                            maskColor = maskColor,
                            rawId = rawId,
                            forceWhiteMask = true
                        )
                        if (badged != null) param.args[0] = badged
                    } catch (t: Throwable) {
                        Prefs.log("WifiGen", "setImageDrawable hook skipped: ${t.message}")
                    }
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
                    try {
                        val iv = param.thisObject as? ImageView ?: return
                        if (!isWifiSignalView(iv)) return

                        if (Prefs.fixQsHeaderWifiTint && isInsideQsHeader(iv)) {
                            enforceHeaderWhiteTint(iv)
                        }
                        if (!Prefs.wifiGenerationIcons) return
                        ensureCallbackRegistered(iv.context)
                        reapplyBadge(iv)
                    } catch (t: Throwable) {
                        Prefs.log("WifiGen", "setImageResource hook skipped: ${t.message}")
                    }
                }
            }
        )

        // 4. Internet / Wi-Fi Quick Settings tile badge overlay (isolated try/catch)
        try {
            hookInternetQsTile(cl)
        } catch (t: Throwable) {
            Prefs.log("WifiGen", "Internet QS tile hook skipped: ${t.message}")
        }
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
                        try {
                            val view = param.thisObject as? View ?: return
                            val iconId = view.resources.getIdentifier("wifi_signal", "id", view.context.packageName)
                            val iv = (if (iconId != 0) view.findViewById<ImageView>(iconId) else null) ?: return

                            val inQsHeader = isInsideQsHeader(iv)
                            val forceWhiteHeader = Prefs.fixQsHeaderWifiTint && inQsHeader

                            if (forceWhiteHeader) {
                                iv.setTag(TAG_LAST_TINT, Color.WHITE)
                                enforceHeaderWhiteTint(iv)
                            } else {
                                if (method == "onDarkChanged" && param.args.size >= 3) {
                                    val tint = param.args[2] as? Int
                                    if (tint != null) iv.setTag(TAG_LAST_TINT, tint)
                                } else if (method == "setStaticDrawableColor" && param.args.isNotEmpty()) {
                                    val tint = param.args[0] as? Int
                                    if (tint != null) iv.setTag(TAG_LAST_TINT, tint)
                                }
                            }

                            if (!Prefs.wifiGenerationIcons) return
                            ensureCallbackRegistered(view.context)
                            reapplyBadge(iv)
                        } catch (t: Throwable) {
                            Prefs.log("WifiGen", "$method hook skipped: ${t.message}")
                        }
                    }
                }
            )
        }
    }

    /**
     * Overlays the Wi-Fi 4 / 5 / 6 / 6E / 7 generation badge directly onto the
     * Internet (and legacy Wi-Fi) Quick Settings tile icon when connected via Wi-Fi.
     */
    private fun hookInternetQsTile(cl: ClassLoader) {
        val tileClasses = listOf(
            "com.android.systemui.qs.tiles.InternetTile",
            "com.android.systemui.qs.tiles.InternetTileNewImpl",
            "com.android.systemui.qs.tiles.WifiTile"
        )
        val drawableIconCls = XposedHelpers.findClassIfExists(
            "com.android.systemui.qs.tileimpl.QSTileImpl\$DrawableIcon",
            cl
        ) ?: return

        val ctor = try {
            drawableIconCls.getDeclaredConstructor(Drawable::class.java).apply {
                isAccessible = true
            }
        } catch (_: Throwable) {
            return
        }

        for (tileClassName in tileClasses) {
            val tileCls = XposedHelpers.findClassIfExists(tileClassName, cl) ?: continue
            XposedBridge.hookAllMethods(
                tileCls,
                "handleUpdateState",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!Prefs.wifiQsTileGeneration) return
                        try {
                            val state = param.args.getOrNull(0) ?: return
                            val tileObj = param.thisObject ?: return

                            val ctx = XposedHelpers.getObjectField(tileObj, "mContext") as? Context
                                ?: return

                            ensureCallbackRegistered(ctx)

                            // Only badge when tile is active AND active network transport is Wi-Fi
                            val tileState = XposedHelpers.getIntField(state, "state")
                            if (tileState != Tile.STATE_ACTIVE) return
                            if (!isActiveWifiTransport(ctx)) return

                            val label = resolveWifiStandardLabel(ctx) ?: return
                            val oldIcon = XposedHelpers.getObjectField(state, "icon") ?: return
                            val baseDrawable = XposedHelpers.callMethod(oldIcon, "getDrawable", ctx) as? Drawable
                                ?: return
                            if (baseDrawable is BadgedWifiDrawable && baseDrawable.label == label) return

                            val badged = drawGenerationBadge(
                                res = ctx.resources,
                                rawBase = baseDrawable,
                                label = label,
                                maskColor = Color.WHITE,
                                rawId = System.identityHashCode(baseDrawable),
                                forceWhiteMask = true
                            ) ?: return

                            val wrapped = ctor.newInstance(badged)
                            XposedHelpers.setObjectField(state, "icon", wrapped)
                        } catch (t: Throwable) {
                            Prefs.log("WifiGen", "QS tile badge skipped: ${t.message}")
                        }
                    }
                }
            )
        }
    }

    private fun isActiveWifiTransport(context: Context): Boolean {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (_: Throwable) {
            false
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

    private fun isInsideQsHeader(view: View): Boolean {
        var p = view.parent
        var depth = 0
        while (p != null && depth < 14) {
            val clsName = p.javaClass.name
            if (QS_HEADER_CLASS_TOKENS.any { clsName.contains(it) }) return true
            if (p is View) {
                val id = p.id
                if (id != View.NO_ID) {
                    val name = try {
                        p.resources.getResourceEntryName(id)
                    } catch (_: Throwable) {
                        ""
                    }
                    if (name in QS_HEADER_IDS) return true
                }
            }
            p = p.parent
            depth++
        }
        return false
    }

    private fun enforceHeaderWhiteTint(iv: ImageView) {
        try {
            iv.clearColorFilter()
            iv.imageTintList = ColorStateList.valueOf(Color.WHITE)
        } catch (_: Throwable) {
            // Ignore view state errors during detachment
        }
    }

    private fun resolveRawDrawable(iv: ImageView, current: Drawable): Drawable? {
        return if (current is BadgedWifiDrawable) {
            iv.getTag(TAG_RAW_DRAWABLE) as? Drawable
        } else {
            iv.setTag(TAG_RAW_DRAWABLE, current)
            current
        }
    }

    private fun resolveMaskColor(iv: ImageView, forceWhiteHeader: Boolean): Int {
        if (forceWhiteHeader) return Color.WHITE
        // If ImageView applies its own imageTintList or colorFilter (standard on A12–17),
        // ALWAYS return opaque WHITE so the pixels aren't multiplied by alpha twice!
        if (iv.imageTintList != null || iv.colorFilter != null) return Color.WHITE
        return (iv.getTag(TAG_LAST_TINT) as? Int) ?: Color.WHITE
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
        val current = iv.drawable ?: return
        val rawBase = resolveRawDrawable(iv, current) ?: return
        val label = resolveWifiStandardLabel(iv.context) ?: return
        val forceWhiteHeader = Prefs.fixQsHeaderWifiTint && isInsideQsHeader(iv)
        val maskColor = resolveMaskColor(iv, forceWhiteHeader)
        val rawId = System.identityHashCode(rawBase)
        if (current is BadgedWifiDrawable && current.label == label && current.maskColor == maskColor && current.rawId == rawId) {
            if (forceWhiteHeader) enforceHeaderWhiteTint(iv)
            return
        }
        val badged = drawGenerationBadge(
            res = iv.resources,
            rawBase = rawBase,
            label = label,
            maskColor = maskColor,
            rawId = rawId,
            forceWhiteMask = true
        ) ?: return
        try {
            applyGuard.set(true)
            if (forceWhiteHeader) enforceHeaderWhiteTint(iv)
            iv.setImageDrawable(badged)
        } finally {
            applyGuard.set(false)
        }
    }

    private fun drawGenerationBadge(
        res: Resources,
        rawBase: Drawable,
        label: String,
        maskColor: Int,
        rawId: Int,
        forceWhiteMask: Boolean
    ): Drawable? {
        return try {
            val w = rawBase.intrinsicWidth.coerceIn(36, 128)
            val h = rawBase.intrinsicHeight.coerceIn(36, 128)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            val drawTarget = rawBase.constantState?.newDrawable(res)?.mutate() ?: rawBase.mutate()
            drawTarget.clearColorFilter()
            if (forceWhiteMask) {
                drawTarget.setTintMode(PorterDuff.Mode.SRC_IN)
                drawTarget.setTint(maskColor)
            }
            drawTarget.setBounds(0, 0, w, h)
            drawTarget.draw(canvas)

            val textSize = if (label.length > 1) h * 0.34f else h * 0.42f
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = maskColor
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
            BadgedWifiDrawable(res, bitmap, label, maskColor, rawId)
        } catch (t: Throwable) {
            Prefs.log("WifiGen", "drawGenerationBadge failed: ${t.message}")
            null
        }
    }
}
