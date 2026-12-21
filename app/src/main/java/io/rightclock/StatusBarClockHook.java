package io.rightclock;

import android.content.Context;
import android.content.res.Resources;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * Relocates the status bar Clock view from status_bar_left_side to the right side
 * of the status bar (inside system_icon_area or system_icons) on Android 9–11.
 *
 * By reparenting the exact existing Clock instance rather than inflating a copy,
 * CollapsedStatusBarFragment visibility toggles and DarkIconDispatcher tinting
 * continue to work automatically with zero desynchronization.
 */
public final class StatusBarClockHook {

    private static final String CLASS_PHONE_STATUS_BAR_VIEW =
            "com.android.systemui.statusbar.phone.PhoneStatusBarView";
    private static final String CLASS_COLLAPSED_SB_FRAGMENT =
            "com.android.systemui.statusbar.phone.CollapsedStatusBarFragment";
    private static final String CLASS_CLOCK =
            "com.android.systemui.statusbar.policy.Clock";

    private static final String VIEW_TAG_MOVED = "rightclock_moved";

    private StatusBarClockHook() {
    }

    public static void install(ClassLoader classLoader) {
        // Primary hook: PhoneStatusBarView.onFinishInflate()
        Class<?> phoneStatusBarViewClass = XposedHelpers.findClassIfExists(
                CLASS_PHONE_STATUS_BAR_VIEW, classLoader);
        if (phoneStatusBarViewClass != null) {
            XposedHelpers.findAndHookMethod(
                    phoneStatusBarViewClass,
                    "onFinishInflate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            View root = (View) param.thisObject;
                            relocateClockSafely(root);
                        }
                    });
            ModuleConfig.log("Hooked PhoneStatusBarView.onFinishInflate");
        } else {
            ModuleConfig.logAlways("PhoneStatusBarView not found; relying on CollapsedStatusBarFragment hook.");
        }

        // Secondary safety hook: re-verify placement after fragment view creation
        // (covers theme/density switches and soft layout reloads on Pie–11).
        Class<?> collapsedFragmentClass = XposedHelpers.findClassIfExists(
                CLASS_COLLAPSED_SB_FRAGMENT, classLoader);
        if (collapsedFragmentClass != null) {
            XposedHelpers.findAndHookMethod(
                    collapsedFragmentClass,
                    "onViewCreated",
                    View.class,
                    Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            View view = (View) param.args[0];
                            if (view != null) {
                                relocateClockSafely(view);
                            }
                        }
                    });
            ModuleConfig.log("Hooked CollapsedStatusBarFragment.onViewCreated");
        }
    }

    private static void relocateClockSafely(View statusBarRoot) {
        ModuleConfig.reloadIfChanged();
        if (!ModuleConfig.isRightClockEnabled()) {
            return;
        }

        try {
            Context context = statusBarRoot.getContext();
            Resources res = context.getResources();
            String pkg = ModuleConfig.SYSTEMUI_PACKAGE;

            int leftSideId = res.getIdentifier("status_bar_left_side", "id", pkg);
            int clockId = res.getIdentifier("clock", "id", pkg);
            int systemIconAreaId = res.getIdentifier("system_icon_area", "id", pkg);
            int systemIconsId = res.getIdentifier("system_icons", "id", pkg);
            int batteryId = res.getIdentifier("battery", "id", pkg);

            ViewGroup leftSide = leftSideId != 0 ? statusBarRoot.findViewById(leftSideId) : null;
            View clockView = null;

            // Scope clock lookup to status_bar_left_side first so we never accidentally
            // touch the QuickStatusBarHeader clock or Keyguard clock.
            if (leftSide != null) {
                if (clockId != 0) {
                    clockView = leftSide.findViewById(clockId);
                }
                if (clockView == null) {
                    clockView = findClockViewRecursive(leftSide);
                }
            }

            if (clockView == null) {
                // Already relocated by an earlier hook invocation?
                View maybeMoved = clockId != 0 ? statusBarRoot.findViewById(clockId) : null;
                if (maybeMoved != null && VIEW_TAG_MOVED.equals(maybeMoved.getTag())) {
                    return;
                }
                ModuleConfig.log("Status bar clock not found in status_bar_left_side; skipping.");
                return;
            }

            ViewGroup systemIconArea = systemIconAreaId != 0 ? statusBarRoot.findViewById(systemIconAreaId) : null;
            ViewGroup systemIcons = systemIconsId != 0 ? statusBarRoot.findViewById(systemIconsId) : null;
            View batteryView = batteryId != 0 ? statusBarRoot.findViewById(batteryId) : null;

            String placement = ModuleConfig.getClockPlacement();
            ViewGroup targetContainer;
            int targetIndex;

            if (ModuleConfig.PLACEMENT_LEFT_OF_BATTERY.equals(placement)
                    && batteryView != null
                    && batteryView.getParent() instanceof ViewGroup) {
                targetContainer = (ViewGroup) batteryView.getParent();
                targetIndex = targetContainer.indexOfChild(batteryView);
            } else if (ModuleConfig.PLACEMENT_STATUS_BAR_END.equals(placement)
                    && systemIconArea != null) {
                targetContainer = systemIconArea;
                targetIndex = 0;
            } else if (systemIconArea != null) {
                targetContainer = systemIconArea;
                targetIndex = targetContainer.getChildCount();
            } else if (systemIcons != null) {
                targetContainer = systemIcons;
                targetIndex = targetContainer.getChildCount();
            } else {
                ModuleConfig.logAlways("No right-side target container found in status bar.");
                return;
            }

            if (clockView.getParent() == targetContainer) {
                return;
            }

            // Detach from left side
            ViewGroup oldParent = (ViewGroup) clockView.getParent();
            if (oldParent != null) {
                oldParent.removeView(clockView);
            }

            // Configure horizontal padding (flips stock clock end-padding to start-padding)
            int startPadPx = dpToPx(context, ModuleConfig.getClockStartPaddingDp());
            int endPadPx = dpToPx(context, ModuleConfig.getClockEndPaddingDp());

            if (ModuleConfig.shouldRespectCutout() && ModuleConfig.PLACEMENT_RIGHT_OF_BATTERY.equals(placement)) {
                // Keep comfortable edge clearance near rounded corners
                endPadPx = Math.max(endPadPx, dpToPx(context, 2));
            }

            clockView.setPaddingRelative(
                    startPadPx,
                    clockView.getPaddingTop(),
                    endPadPx,
                    clockView.getPaddingBottom()
            );

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            );
            lp.gravity = Gravity.CENTER_VERTICAL;
            clockView.setLayoutParams(lp);
            clockView.setTag(VIEW_TAG_MOVED);

            // Prevent negative/out-of-bounds index if view tree differed on OEM ROM
            int safeIndex = Math.max(0, Math.min(targetIndex, targetContainer.getChildCount()));
            targetContainer.addView(clockView, safeIndex);
            targetContainer.requestLayout();

            ModuleConfig.log("Moved status bar clock to " + placement + " (index " + safeIndex + ")");
        } catch (Throwable t) {
            ModuleConfig.logAlways("Error relocating status bar clock: " + t.getMessage());
        }
    }

    private static View findClockViewRecursive(ViewGroup root) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (CLASS_CLOCK.equals(child.getClass().getName())
                    || child.getClass().getName().endsWith(".Clock")) {
                return child;
            }
            if (child instanceof ViewGroup) {
                View nested = findClockViewRecursive((ViewGroup) child);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static int dpToPx(Context context, int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                dp,
                context.getResources().getDisplayMetrics()
        ));
    }
}
