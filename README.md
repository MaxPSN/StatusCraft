# SilhouetteX — Android 12–17 Xposed Module

A lightweight LSPosed / Xposed module targeting **Android 12 (API 31) through Android 17** on AOSP-based ROMs.

## Included Toggles
- **Force legacy PNG icons (Launcher & Recents)**: Hooks `LauncherActivityInfo.getIcon()`, `IconProvider`, and `PackageItemInfo` to bypass `mipmap-anydpi-v26` via APK Zip lookup + API-25 `AssetManager` fallback. Leaves non-legacy/blacklisted apps untouched so your launcher's own adaptive icon settings keep working.
- **Fallback app blacklist**: Exclude packages (e.g., future Unity apps without legacy icons) so they always fall back cleanly to adaptive icons.
- **Full-color adaptive icons in status bar & notifications**: Removes monochrome tinting and resolves full-color app drawables.
- **Right-side status bar clock**: Reparents SystemUI's `clock` view next to `battery` with configurable gap (`clock_gap_dp`) and overrides `status_bar_clock_starting_padding`.
- **Remove privacy indicator right padding**: Collapses reserved blank end-side padding while keeping the active green camera/mic dot visible.
- **Wi-Fi 4 / 5 / 6 / 6E / 7 status icons**: Uses `ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)` and hooks both `StatusBarWifiView` and `ModernStatusBarWifiView` pipeline updates.

## Target Scopes (LSPosed)
- `android`
- `com.android.systemui`
- `com.android.launcher3`
- `com.google.android.apps.nexuslauncher`

## Building the APK
```bash
gradle wrapper --gradle-version 8.7
./gradlew assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

## Automated Build (GitHub Actions)
Push this folder to a GitHub repository and download the compiled APK artifact from the **Build SilhouetteX APK** workflow run.

## Activation
1. Install `app-debug.apk`.
2. Open **LSPosed Manager → Modules → SilhouetteX**.
3. Enable the module and ensure the target scopes above are checked.
4. Reboot once, then use **Restart SystemUI** / **Restart Launcher** inside the app after changing toggles.
