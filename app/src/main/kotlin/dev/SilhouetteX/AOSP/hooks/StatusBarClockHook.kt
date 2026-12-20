package dev.SilhouetteX.AOSP.hooks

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

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader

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

        // Also hook PhoneStatusBarView.onFinishInflate for Android 15–17 layouts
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

    private fun moveClockToRight(statusBarRoot: View) {
        try {
            val res = statusBarRoot.resources
            val pkg = statusBarRoot.context.packageName
            val clockId = res.getIdentifier("clock", "id", pkg)
            val systemIconsId = res.getIdentifier("system_icons", "id", pkg)
            val endSideId = res.getIdentifier("status_bar_end_side_content", "id", pkg)
            val batteryId = res.getIdentifier("batteryRemainingIcon", "id", pkg)

            val clockView = statusBarRoot.findViewById<TextView>(clockId) ?: return
            if (clockView.getTag(TAG_REPARENTED) == true) return

            val targetContainer = (statusBarRoot.findViewById<ViewGroup>(endSideId)
                ?: statusBarRoot.findViewById<ViewGroup>(systemIconsId)) ?: return

            // Remove excess trailing padding on the icons container before appending clock
            val systemIcons = statusBarRoot.findViewById<ViewGroup>(systemIconsId)
            systemIcons?.setPaddingRelative(
                systemIcons.paddingStart,
                systemIcons.paddingTop,
                0,
                systemIcons.paddingBottom
            )
            // Trim trailing margin on battery view that creates a weird gap before the clock
            val battery = statusBarRoot.findViewById<View>(batteryId)
            (battery?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { blp ->
                blp.marginEnd = 0
                battery.layoutParams = blp
            }

            (clockView.parent as? ViewGroup)?.removeView(clockView)

            val dp = statusBarRoot.resources.displayMetrics.density
            // Strip AOSP's left-side XML paddingStart/paddingEnd and minWidth which caused the weird left gap
            clockView.setPaddingRelative(
                (2 * dp).toInt(),
                clockView.paddingTop,
                0,
                clockView.paddingBottom
            )
            clockView.minWidth = 0
            clockView.minimumWidth = 0
            clockView.includeFontPadding = false
            clockView.translationX = 0f

            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = (2 * dp).toInt()
                marginEnd = 0
            }

            clockView.layoutParams = lp
            clockView.gravity = Gravity.CENTER_VERTICAL or Gravity.END
            targetContainer.addView(clockView)
            clockView.setTag(TAG_REPARENTED, true)
            Prefs.log("Clock", "Moved status bar clock snugly to end container")
        } catch (t: Throwable) {
            Prefs.log("Clock", "Failed to reparent clock: ${t.message}")
        }
    }
}
