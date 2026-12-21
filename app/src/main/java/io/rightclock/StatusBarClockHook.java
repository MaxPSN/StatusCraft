package io.rightclock;

import android.content.Context;
import android.content.res.Resources;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * Relocates the status bar Clock view from status_bar_left_side to the right side
 * of the status bar on Android 9–11.
 *
 * Important AOSP Pie–11 fix:
 * res/layout/system_icons.xml declares @id/system_icons with layout_width="match_parent"
 * on most builds. Adding the Clock as a sibling AFTER system_icons inside system_icon_area
 * pushes it off the right edge (0px visible). Inserting the Clock directly INSIDE
 * system_icons (as a sibling of @id/statusIcons and @id/battery with weight=0) keeps it
 * flush, measured, and visible across AOSP, Pixel, and LineageOS builds.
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
            int contentsId = res.getIdentifier("status_bar_contents", "id", pkg);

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

            ViewGroup statusBarContents = contentsId != 0 ? statusBarRoot.findViewById(contentsId) : null;
            ViewGroup systemIconArea = systemIconAreaId != 0 ? statusBarRoot.findViewById(systemIconAreaId) : null;
            ViewGroup systemIcons = systemIconsId != 0 ? statusBarRoot.findViewById(systemIconsId) : null;
            View batteryView = batteryId != 0 ? statusBarRoot.findViewById(batteryId) : null;

            // Prefer the direct parent of @id/battery (normally @id/system_icons) because it is
            // the horizontal LinearLayout that owns both @id/statusIcons and @id/battery.
            ViewGroup batteryParent = (batteryView != null && batteryView.getParent() instanceof ViewGroup)
                    ? (ViewGroup) batteryView.getParent()
                    : null;

            ViewGroup preferredRightRow = systemIcons != null
                    ? systemIcons
                    : (batteryParent != null ? batteryParent : systemIconArea);

            if (preferredRightRow == null) {
                ModuleConfig.logAlways("No right-side target container found in status bar.");
                return;
            }

            String placement = ModuleConfig.getClockPlacement();
            ViewGroup targetContainer = preferredRightRow;
            int targetIndex;

            if (ModuleConfig.PLACEMENT_LEFT_OF_BATTERY.equals(placement)
                    && batteryView != null
                    && batteryView.getParent() == preferredRightRow) {
                targetIndex = preferredRightRow.indexOfChild(batteryView);
            } else if (ModuleConfig.PLACEMENT_STATUS_BAR_END.equals(placement)) {
                targetIndex = 0;
            } else if (batteryView != null && batteryView.getParent() == preferredRightRow) {
                // Default right_of_battery: insert INSIDE system_icons right after battery
                // so a match_parent system_icons never pushes the clock off-screen.
                targetIndex = preferredRightRow.indexOfChild(batteryView) + 1;
            } else {
                targetIndex = preferredRightRow.getChildCount();
            }

            if (clockView.getParent() == targetContainer) {
                return;
            }

            // Ensure containers never clip relocated clock horizontally.
            disableClipping(statusBarContents);
            disableClipping(systemIconArea);
            disableClipping(targetContainer);

            // If targetContainer is system_icon_area (no system_icons found), prevent a
            // match_parent sibling from pushing the clock outside the right boundary.
            if (targetContainer == systemIconArea && systemIcons != null && systemIcons.getParent() == systemIconArea) {
                ensureWrapWidth(systemIcons);
            }

            if (targetContainer instanceof LinearLayout) {
                ((LinearLayout) targetContainer).setOrientation(LinearLayout.HORIZONTAL);
            }

            final int originalVisibility = clockView.getVisibility();

            // Detach from status_bar_left_side.
            ViewGroup oldParent = (ViewGroup) clockView.getParent();
            if (oldParent != null) {
                oldParent.removeView(clockView);
            }

            // Configure horizontal padding (flips stock clock end-padding to start-padding).
            int startPadPx = dpToPx(context, ModuleConfig.getClockStartPaddingDp());
            int endPadPx = dpToPx(context, ModuleConfig.getClockEndPaddingDp());

            if (ModuleConfig.shouldRespectCutout() && ModuleConfig.PLACEMENT_RIGHT_OF_BATTERY.equals(placement)) {
                endPadPx = Math.max(endPadPx, dpToPx(context, 2));
            }

            clockView.setPaddingRelative(
                    startPadPx,
                    clockView.getPaddingTop(),
                    endPadPx,
                    clockView.getPaddingBottom()
            );

            // Reset layout/display properties that could hide or collapse the relocated view.
            clockView.setMinimumWidth(0);
            clockView.setTranslationX(0f);
            clockView.setAlpha(1f);
            if (clockView instanceof TextView) {
                TextView tv = (TextView) clockView;
                tv.setSingleLine(true);
                tv.setMaxLines(1);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            }

            ViewGroup.LayoutParams lp = createCompatibleLayoutParams(targetContainer);
            clockView.setLayoutParams(lp);
            clockView.setTag(VIEW_TAG_MOVED);

            int safeIndex = Math.max(0, Math.min(targetIndex, targetContainer.getChildCount()));
            targetContainer.addView(clockView, safeIndex);

            // Ensure target row and status bar re-measure with the relocated Clock.
            targetContainer.requestLayout();
            if (systemIconArea != null && systemIconArea != targetContainer) {
                systemIconArea.requestLayout();
            }
            statusBarRoot.requestLayout();

            final View movedClock = clockView;
            final ViewGroup finalContainer = targetContainer;
            movedClock.post(() -> {
                try {
                    if (originalVisibility == View.VISIBLE && movedClock.getVisibility() == View.GONE) {
                        movedClock.setVisibility(View.VISIBLE);
                    }
                    XposedHelpers.callMethod(movedClock, "updateClock");
                } catch (Throwable ignored) {
                }
                finalContainer.invalidate();
                ModuleConfig.log("Clock layout check: w=" + movedClock.getWidth()
                        + " h=" + movedClock.getHeight()
                        + " vis=" + movedClock.getVisibility()
                        + " parent=" + finalContainer.getClass().getSimpleName()
                        + " x=" + movedClock.getX());
            });

            String containerName = targetContainer.getId() != View.NO_ID
                    ? res.getResourceEntryName(targetContainer.getId())
                    : targetContainer.getClass().getSimpleName();
            ModuleConfig.log("Moved status bar clock to " + placement
                    + " inside " + containerName
                    + " (index " + safeIndex + ")");
        } catch (Throwable t) {
            ModuleConfig.logAlways("Error relocating status bar clock: " + t.getMessage());
        }
    }

    private static ViewGroup.LayoutParams createCompatibleLayoutParams(ViewGroup parent) {
        if (parent instanceof LinearLayout) {
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0f
            );
            llp.gravity = Gravity.CENTER_VERTICAL;
            return llp;
        }
        if (parent instanceof FrameLayout) {
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER_VERTICAL | Gravity.END
            );
            return flp;
        }
        return new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
    }

    private static void ensureWrapWidth(View view) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) {
            return;
        }
        lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).weight = 0f;
        }
        view.setLayoutParams(lp);
    }

    private static void disableClipping(ViewGroup group) {
        if (group != null) {
            group.setClipChildren(false);
            group.setClipToPadding(false);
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
