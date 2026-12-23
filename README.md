# StatusCraft — Android 12–17 SystemUI Xposed Module

A lightweight LSPosed / Xposed module targeting **Android 12 (API 31) through Android 17** on AOSP-based ROMs. Scopes exclusively to `com.android.systemui`.

## Included Toggles
- **Full-color adaptive icons in status bar & notifications**: Removes monochrome tinting and resolves full-color app drawables with optional transparent background extraction.
- **Right-side status bar clock**: Reparents SystemUI's `clock` view next to `battery` with configurable gap (`clock_gap_dp`) and overrides `status_bar_clock_starting_padding`.
- **Show seconds in pulled-down clock**: Enables live seconds exclusively on Quick Settings / shade header clock views (`mShowSeconds` + `updateShowSeconds()`, with format fallback).
- **Remove privacy indicator right padding**: Collapses reserved blank end-side padding while keeping the active green camera/mic dot visible.
- **Wi-Fi 4 / 5 / 6 / 6E / 7 status bar icons**: Uses `ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)` and hooks both `StatusBarWifiView` and `ModernStatusBarWifiView` pipeline updates.
- **Wi-Fi type badge in Internet QS tile**: Hooks `InternetTile`, `InternetTileNewImpl`, and `WifiTile` `handleUpdateState()` to display the active Wi-Fi standard badge inside the tile icon.
- **Android 13 QS header Wi-Fi tint fix**: Replaces global tint state with per-view tags and forces crisp white tint inside Quick Settings headers so light-wallpaper dark tint never leaks into the dark shade.

## Target Scope (LSPosed)
- `com.android.systemui`

## Building the APK
```bash
gradle wrapper --gradle-version 8.7
./gradlew assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

## Automated Build (GitHub Actions)
Push this folder to a GitHub repository and download the compiled APK artifact from the **Build StatusCraft APK** workflow run.

## Activation
1. Install `app-debug.apk`.
2. Open **LSPosed Manager → Modules → StatusCraft**.
3. Enable the module and ensure `com.android.systemui` is checked.
4. Reboot once, then use **Restart SystemUI** inside the app after changing toggles.
