package io.StatusCraft.AOSP.hooks

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.service.notification.StatusBarNotification
import android.widget.ImageView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.StatusCraft.AOSP.Prefs

object NotificationIconHook {

    private const val TAG_COLOR_ICON = 0x51_4C_4F_52

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookStatusBarIconView(cl)
        hookNotificationHeader(cl)
    }

    private fun hookStatusBarIconView(cl: ClassLoader) {
        val sbivClass = XposedHelpers.findClassIfExists(
            "com.android.systemui.statusbar.StatusBarIconView", cl
        ) ?: return

        XposedBridge.hookAllMethods(
            sbivClass,
            "set",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!Prefs.colorNotificationIcons) return
                    val view = param.thisObject as? ImageView ?: return
                    val sbn = try {
                        XposedHelpers.getObjectField(view, "mNotification") as? StatusBarNotification
                    } catch (_: Throwable) {
                        null
                    } ?: return

                    val appIcon = resolveAppAdaptiveIcon(view.context, sbn.packageName) ?: return
                    view.clearColorFilter()
                    view.imageTintList = null
                    view.setImageDrawable(appIcon)
                    view.setTag(TAG_COLOR_ICON, true)
                }
            }
        )

        val colorMethods = arrayOf("setStaticDrawableColor", "setDecorColor", "updateIconColor", "setIconColor")
        for (methodName in colorMethods) {
            XposedBridge.hookAllMethods(
                sbivClass,
                methodName,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!Prefs.colorNotificationIcons) return
                        val view = param.thisObject as? ImageView ?: return
                        if (view.getTag(TAG_COLOR_ICON) == true) {
                            view.clearColorFilter()
                            view.imageTintList = null
                            param.result = null
                        }
                    }
                }
            )
        }
    }

    private fun hookNotificationHeader(cl: ClassLoader) {
        val headerWrapper = XposedHelpers.findClassIfExists(
            "com.android.systemui.statusbar.notification.row.wrapper.NotificationHeaderViewWrapper",
            cl
        ) ?: return

        XposedBridge.hookAllMethods(
            headerWrapper,
            "onContentUpdated",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!Prefs.colorNotificationIcons) return
                    val row = param.args.getOrNull(0) ?: return
                    val entry = try {
                        XposedHelpers.callMethod(row, "getEntry")
                    } catch (_: Throwable) {
                        null
                    } ?: return
                    val sbn = try {
                        XposedHelpers.callMethod(entry, "getSbn") as? StatusBarNotification
                    } catch (_: Throwable) {
                        null
                    } ?: return

                    val iconView = try {
                        XposedHelpers.getObjectField(param.thisObject, "mIcon") as? ImageView
                    } catch (_: Throwable) {
                        null
                    } ?: return

                    val colorIcon = resolveAppAdaptiveIcon(iconView.context, sbn.packageName) ?: return
                    iconView.clearColorFilter()
                    iconView.imageTintList = null
                    iconView.background = null
                    iconView.setImageDrawable(colorIcon)
                }
            }
        )
    }

    private fun resolveAppAdaptiveIcon(context: Context, packageName: String): Drawable? {
        return try {
            val pm: PackageManager = context.packageManager
            val rawIcon = pm.getApplicationIcon(packageName)
            if (rawIcon is AdaptiveIconDrawable && Prefs.transparentNotificationBackground) {
                extractTransparentForeground(context.resources, rawIcon)
            } else {
                rawIcon
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractTransparentForeground(
        res: Resources?,
        adaptive: AdaptiveIconDrawable
    ): Drawable {
        return try {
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
        }
    }
}
