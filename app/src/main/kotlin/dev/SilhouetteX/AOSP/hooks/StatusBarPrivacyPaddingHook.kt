package dev.SilhouetteX.AOSP.hooks

import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.SilhouetteX.AOSP.Prefs

/**
 * Collapses the reserved blank end-side space allocated for the privacy indicator dot
 * on Android 12–17 WITHOUT hiding the camera/microphone privacy indicator itself.
 */
object StatusBarPrivacyPaddingHook {

    private val PADDING_DIMEN_NAMES = setOf(
        "ongoing_appops_dot_min_padding",
        "status_bar_icons_padding_end",
        "status_bar_padding_end"
    )

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookPrivacyDimensions()
        hookPrivacyDotViewController(cl)
        hookStatusBarContainers(cl)
    }

    private fun hookPrivacyDimensions() {
        try {
            XposedHelpers.findAndHookMethod(
                Resources::class.java,
                "getDimensionPixelSize",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!Prefs.removePrivacyIndicatorPadding) return
                        val res = param.thisObject as? Resources ?: return
                        val resId = param.args.getOrNull(0) as? Int ?: return
                        val name = try {
                            res.getResourceEntryName(resId)
                        } catch (_: Throwable) {
                            return
                        }
                        if (name in PADDING_DIMEN_NAMES) {
                            param.result = 0
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            Prefs.log("PrivacyPad", "getDimensionPixelSize hook skipped: ${t.message}")
        }
    }

    /**
     * When no privacy dot is active, ensure its container uses GONE / 0 width instead of
     * reserving INVISIBLE black space. When camera/mic IS active, the dot remains visible.
     */
    private fun hookPrivacyDotViewController(cl: ClassLoader) {
        val controllerClasses = listOf(
            "com.android.systemui.statusbar.events.PrivacyDotViewController",
            "com.android.systemui.privacy.PrivacyDotViewController"
        )
        for (clsName in controllerClasses) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            val methods = arrayOf("setNewRotation", "updateRotations", "updateUiState", "hideDotView", "showDotView")
            for (method in methods) {
                XposedBridge.hookAllMethods(
                    cls,
                    method,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!Prefs.removePrivacyIndicatorPadding) return
                            collapseDotPadding(param.thisObject)
                        }
                    }
                )
            }
        }
    }

    private fun hookStatusBarContainers(cl: ClassLoader) {
        val fragmentClass = XposedHelpers.findClassIfExists(
            "com.android.systemui.statusbar.phone.fragment.CollapsedStatusBarFragment", cl
        ) ?: XposedHelpers.findClassIfExists(
            "com.android.systemui.statusbar.phone.CollapsedStatusBarFragment", cl
        ) ?: return

        XposedBridge.hookAllMethods(
            fragmentClass,
            "onViewCreated",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!Prefs.removePrivacyIndicatorPadding) return
                    val root = param.args.getOrNull(0) as? View ?: return
                    stripEndPadding(root)
                }
            }
        )
    }

    private fun collapseDotPadding(controller: Any) {
        val fields = arrayOf("tl", "tr", "bl", "br")
        for (field in fields) {
            val dotView = try {
                XposedHelpers.getObjectField(controller, field) as? View
            } catch (_: Throwable) {
                null
            } ?: continue
            dotView.setPaddingRelative(dotView.paddingStart, dotView.paddingTop, 0, dotView.paddingBottom)
            (dotView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.marginEnd = 0
                lp.rightMargin = 0
                dotView.layoutParams = lp
            }
        }
    }

    private fun stripEndPadding(root: View) {
        val res = root.resources
        val pkg = root.context.packageName
        val ids = arrayOf(
            "status_bar_contents",
            "status_bar_end_side_container",
            "status_bar_end_side_content",
            "system_icon_area",
            "system_icons",
            "privacy_container"
        )
        for (name in ids) {
            val id = res.getIdentifier(name, "id", pkg)
            if (id == 0) continue
            val view = root.findViewById<View>(id) ?: continue
            view.setPaddingRelative(view.paddingStart, view.paddingTop, 0, view.paddingBottom)
            (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                if (lp.marginEnd > 0) {
                    lp.marginEnd = 0
                    view.layoutParams = lp
                }
            }
        }
    }
}
