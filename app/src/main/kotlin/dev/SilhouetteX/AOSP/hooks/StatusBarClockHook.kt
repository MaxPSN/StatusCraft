package dev.SilhouetteX.AOSP.hooks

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
import dev.SilhouetteX.AOSP.Prefs

object StatusBarClockHook {

    private const val TAG_REPARENTED = 0x43_4C_4B_52
    private const val TAG_WATCHED = 0x43_4C_4B_57

    private val CLOCK_PADDING_DIMENS = setOf(
        "status_bar_clock_starting_padding",
        "status_bar_clock_end_padding",
        "status_bar_system_icon_spacing"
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
            XposedBridge.hookAllMethods(
                clockClass,
                "getSmallTime",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!Prefs.clockShowAmPm) return
                        try {
                            XposedHelpers.setIntField(param.thisObject, "mAmPmStyle", 1 /* AM_PM_STYLE_SMALL */)
                        } catch (_: Throwable) {
                            // Ignore field rename on modified ROMs
                        }
                    }
                }
            )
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

            // Remove trailing padding/margins on ALL status bar icon containers & BatteryMeterView
            val batteryNames = arrayOf("battery", "batteryRemainingIcon", "battery_meter_view")
            for (bName in batteryNames) {
                val bId = res.getIdentifier(bName, "id", pkg)
                if (bId != 0) stripEndSpacing(statusBarRoot.findViewById(bId))
            }
            stripEndSpacing(statusBarRoot.findViewById(statusIconsId))
            stripEndSpacing(statusBarRoot.findViewById(systemIconsId))
            stripEndSpacing(statusBarRoot.findViewById(systemIconAreaId))

            // Also strip paddingEnd on the last child inside system_icons (usually BatteryMeterView)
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
