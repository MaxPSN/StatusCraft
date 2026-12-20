package io.StatusCraft.AOSP.hooks

import android.content.res.Resources
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.StatusCraft.AOSP.Prefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object StatusBarClockHook {

    private const val TAG_REPARENTED = 0x43_4C_4B_52
    private const val TAG_WATCHED = 0x43_4C_4B_57
    private val secondsGuard = ThreadLocal.withInitial { false }

    private val CLOCK_PADDING_DIMENS = setOf(
        "status_bar_clock_starting_padding",
        "status_bar_clock_end_padding",
        "status_bar_system_icon_spacing"
    )

    private val HEADER_CLOCK_IDS = setOf(
        "header_clock",
        "qs_clock",
        "clock_header",
        "big_clock"
    )

    private val HEADER_PARENT_IDS = setOf(
        "qs_header",
        "split_shade_status_bar",
        "combined_qs_headers",
        "quick_qs_status_icons",
        "header_system_icons"
    )

    private val HEADER_PARENT_CLASS_TOKENS = arrayOf(
        "QuickStatusBarHeader",
        "ShadeHeaderView",
        "CombinedShadeHeaders",
        "QuickQSPanelHeader",
        "LargeScreenShadeHeader"
    )

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader

        // Override AOSP's clock starting/end padding dimens so SystemUI cannot re-inject the gap
        hookClockDimensions()

        val fragmentClasses = listOf(
            "com.android.systemui.statusbar.phone.fragment.CollapsedStatusBarFragment",
            "com.android.systemui.statusbar.phone.CollapsedStatusBarFragment"
        )
        for (name in fragmentClasses) {
            val fragmentClass = XposedHelpers.findClassIfExists(name, cl) ?: continue
            XposedBridge.hookAllMethods(
                fragmentClass,
                "onViewCreated",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!Prefs.clockRightSide) return
                        val root = param.args.getOrNull(0) as? View ?: return
                        moveClockToRight(root)
                    }
                }
            )
        }

        val phoneBarClass = XposedHelpers.findClassIfExists(
            "com.android.systemui.statusbar.phone.PhoneStatusBarView", cl
        )
        if (phoneBarClass != null) {
            XposedBridge.hookAllMethods(
                phoneBarClass,
                "onFinishInflate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!Prefs.clockRightSide) return
                        val root = param.thisObject as? View ?: return
                        moveClockToRight(root)
                    }
                }
            )
        }

        val clockClass = XposedHelpers.findClassIfExists(
            "com.android.systemui.statusbar.policy.Clock", cl
        )
        if (clockClass != null) {
            hookClockAmPmAndHeaderSeconds(clockClass)
        }
    }

    private fun hookClockAmPmAndHeaderSeconds(clockClass: Class<*>) {
        // Sync AOSP's built-in mShowSeconds ticker strictly on pulled-down QS/shade header clocks
        val syncMethods = arrayOf("onAttachedToWindow", "updateClock")
        for (methodName in syncMethods) {
            XposedBridge.hookAllMethods(
                clockClass,
                methodName,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (secondsGuard.get() == true) return
                        val view = param.thisObject as? View ?: return
                        if (!isHeaderClock(view)) return
                        syncHeaderSecondsFlag(param.thisObject, Prefs.qsClockShowSeconds)
                    }
                }
            )
        }

        XposedBridge.hookAllMethods(
            clockClass,
            "getSmallTime",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (Prefs.clockShowAmPm) {
                        try {
                            XposedHelpers.setIntField(param.thisObject, "mAmPmStyle", 1 /* AM_PM_STYLE_SMALL */)
                        } catch (_: Throwable) {
                            // Ignore field rename on modified ROMs
                        }
                    }

                    val view = param.thisObject as? View ?: return
                    if (isHeaderClock(view) && secondsGuard.get() != true) {
                        syncHeaderSecondsFlag(param.thisObject, Prefs.qsClockShowSeconds)
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    if (!Prefs.qsClockShowSeconds || !isHeaderClock(view)) return

                    val current = param.result as? CharSequence ?: return
                    val text = current.toString()
                    // Already contains seconds (e.g. 20:42:15 or 8:42:15 PM)
                    if (text.count { it == ':' } >= 2) return

                    // Fallback for ROM forks where mShowSeconds is renamed or bypassed
                    val sec = SimpleDateFormat("ss", Locale.getDefault()).format(Date())
                    val timeMatch = Regex("""(\d{1,2}:\d{2})""").find(text) ?: return
                    val updated = text.replaceRange(timeMatch.range, "${timeMatch.value}:$sec")
                    param.result = updated
                }
            }
        )
    }

    private fun syncHeaderSecondsFlag(clockObj: Any, enabled: Boolean) {
        try {
            val current = XposedHelpers.getBooleanField(clockObj, "mShowSeconds")
            if (current != enabled) {
                XposedHelpers.setBooleanField(clockObj, "mShowSeconds", enabled)
                secondsGuard.set(true)
                try {
                    XposedHelpers.callMethod(clockObj, "updateShowSeconds")
                } finally {
                    secondsGuard.set(false)
                }
                Prefs.log("Clock", "QS header clock mShowSeconds=$enabled")
            }
        } catch (_: Throwable) {
            // Fallback in getSmallTime() afterHook handles forks without mShowSeconds
        }
    }

    private fun isHeaderClock(view: View): Boolean {
        val ownName = safeEntryName(view)
        if (ownName in HEADER_CLOCK_IDS) return true

        var p = view.parent
        var depth = 0
        while (p != null && depth < 12) {
            val clsName = p.javaClass.name
            if (HEADER_PARENT_CLASS_TOKENS.any { clsName.contains(it) }) return true
            if (p is View && safeEntryName(p) in HEADER_PARENT_IDS) return true
            p = p.parent
            depth++
        }
        return false
    }

    private fun safeEntryName(view: View): String {
        val id = view.id
        if (id == View.NO_ID) return ""
        return try {
            view.resources.getResourceEntryName(id)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun hookClockDimensions() {
        try {
            XposedHelpers.findAndHookMethod(
                Resources::class.java,
                "getDimensionPixelSize",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!Prefs.clockRightSide) return
                        val res = param.thisObject as? Resources ?: return
                        val resId = param.args.getOrNull(0) as? Int ?: return
                        val name = try {
                            res.getResourceEntryName(resId)
                        } catch (_: Throwable) {
                            return
                        }
                        if (name in CLOCK_PADDING_DIMENS) {
                            val dp = res.displayMetrics.density
                            param.result = when (name) {
                                "status_bar_clock_starting_padding" -> (Prefs.clockGapDp * dp).toInt()
                                "status_bar_clock_end_padding" -> 0
                                "status_bar_system_icon_spacing" -> (2 * dp).toInt()
                                else -> param.result
                            }
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            Prefs.log("Clock", "getDimensionPixelSize hook skipped: ${t.message}")
        }
    }

    private fun stripEndSpacing(view: View?) {
        view ?: return
        if (view.paddingEnd != 0) {
            view.setPaddingRelative(view.paddingStart, view.paddingTop, 0, view.paddingBottom)
        }
        (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            if (lp.marginEnd != 0 || lp.rightMargin != 0) {
                lp.marginEnd = 0
                lp.rightMargin = 0
                view.layoutParams = lp
            }
        }
    }

    private fun enforceClockSpacing(clockView: TextView) {
        val dp = clockView.resources.displayMetrics.density
        val gapPx = (Prefs.clockGapDp * dp).toInt()
        if (clockView.paddingStart != gapPx || clockView.paddingEnd != 0) {
            clockView.setPaddingRelative(gapPx, clockView.paddingTop, 0, clockView.paddingBottom)
        }
        clockView.minWidth = 0
        clockView.minimumWidth = 0
        clockView.includeFontPadding = false
        clockView.translationX = 0f
        (clockView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            if (lp.marginStart != 0 || lp.marginEnd != 0) {
                lp.marginStart = 0
                lp.marginEnd = 0
                clockView.layoutParams = lp
            }
        }
    }

    private fun moveClockToRight(statusBarRoot: View) {
        try {
            val res = statusBarRoot.resources
            val pkg = statusBarRoot.context.packageName
            val clockId = res.getIdentifier("clock", "id", pkg)
            val systemIconsId = res.getIdentifier("system_icons", "id", pkg)
            val endSideId = res.getIdentifier("status_bar_end_side_content", "id", pkg)
            val systemIconAreaId = res.getIdentifier("system_icon_area", "id", pkg)
            val statusIconsId = res.getIdentifier("statusIcons", "id", pkg)

            val clockView = statusBarRoot.findViewById<TextView>(clockId) ?: return
            if (clockView.getTag(TAG_REPARENTED) == true) {
                enforceClockSpacing(clockView)
                return
            }

            val targetContainer = (statusBarRoot.findViewById<ViewGroup>(endSideId)
                ?: statusBarRoot.findViewById<ViewGroup>(systemIconsId)) ?: return

            val batteryNames = arrayOf("battery", "batteryRemainingIcon", "battery_meter_view")
            for (bName in batteryNames) {
                val bId = res.getIdentifier(bName, "id", pkg)
                if (bId != 0) stripEndSpacing(statusBarRoot.findViewById(bId))
            }
            stripEndSpacing(statusBarRoot.findViewById(statusIconsId))
            stripEndSpacing(statusBarRoot.findViewById(systemIconsId))
            stripEndSpacing(statusBarRoot.findViewById(systemIconAreaId))

            val systemIconsGroup = statusBarRoot.findViewById<ViewGroup>(systemIconsId)
            if (systemIconsGroup != null && systemIconsGroup.childCount > 0) {
                stripEndSpacing(systemIconsGroup.getChildAt(systemIconsGroup.childCount - 1))
            }

            (clockView.parent as? ViewGroup)?.removeView(clockView)

            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = 0
                marginEnd = 0
            }

            clockView.layoutParams = lp
            clockView.gravity = Gravity.CENTER_VERTICAL or Gravity.END
            enforceClockSpacing(clockView)

            if (clockView.getTag(TAG_WATCHED) != true) {
                clockView.setTag(TAG_WATCHED, true)
                clockView.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    if (!Prefs.clockRightSide) return@addOnLayoutChangeListener
                    (v as? TextView)?.let { enforceClockSpacing(it) }
                    stripEndSpacing(statusBarRoot.findViewById(systemIconsId))
                }
            }

            targetContainer.addView(clockView)
            clockView.setTag(TAG_REPARENTED, true)
            Prefs.log("Clock", "Moved clock right with gap=${Prefs.clockGapDp}dp")
        } catch (t: Throwable) {
            Prefs.log("Clock", "Failed to reparent clock: ${t.message}")
        }
    }
}
