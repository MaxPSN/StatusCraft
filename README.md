# RightClock & QS Seconds

An LSPosed module for **Android 9 Pie (API 28)**, **Android 10 (API 29)**, and **Android 11 (API 30)** that:

1. Moves the status bar clock from the left side (`status_bar_left_side`) back to the right side (`system_icon_area` / `system_icons`) while keeping `DarkIconDispatcher` tinting and `CollapsedStatusBarFragment` visibility rules intact.
2. Adds live ticking **seconds** to the pulled-down **Quick Settings panel** header clock (`QuickStatusBarHeader`) using a `WeakHashMap` so battery drain and view leaks are avoided.

## Default Configuration Baked Into This Project

- **Package name:** `io.rightclock`
- **Right-side clock:** Enabled (`right_of_battery`, 1dp start / 1dp end padding)
- **QS panel clock seconds:** Enabled (expanded only, format: `system`)
- **Status bar seconds:** Disabled (QS only)
- **In-app Settings Activity:** Included (uses LSPosed New XSharedPreferences)

## How to Build the APK

### Option 1: Android Studio
1. Extract this ZIP and open the folder in Android Studio.
2. Wait for Gradle sync to finish (JDK 11 or 17 recommended).
3. Choose **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
4. Find the compiled APK at `app/build/outputs/apk/debug/app-debug.apk`.

### Option 2: GitHub Actions (No Local Android SDK Needed)
1. Push this extracted folder to a new GitHub repository.
2. Open the **Actions** tab and run **Build LSPosed APK**.
3. Download the compiled `app-debug.apk` artifact.

## Activate in LSPosed Manager

1. Install `app-debug.apk`.
2. Open **LSPosed Manager → Modules → RightClock & QS Seconds**.
3. Enable the module and verify **System UI** (`com.android.systemui`) is checked in the scope list.
4. Reboot your device (or soft-restart System UI via `adb shell pkill -f com.android.systemui`).
