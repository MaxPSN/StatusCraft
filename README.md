# Hello There

Yeah just another Google Ai Studio vibecoded xposed module to unfucks what Android Pie, Android 11 and Android 12 did
Still debugging it

below is the untouched readme

# SilhouetteX — Android 12–17 Xposed Module

A lightweight LSPosed / Xposed module targeting **Android 12 (API 31) through Android 17** on AOSP-based ROMs.

## Included Toggles
- **Prefer legacy icons (Launcher & Recents)**: Skips `mipmap-anydpi-v26` adaptive XML when a legacy bitmap icon exists.
- **Remove forced white circle wrapper**: Prevents Launcher3 `BaseIconFactory` from wrapping non-adaptive icons inside an opaque plate.
- **Transparent adaptive icon background (100%)**: Strips the background layer of `AdaptiveIconDrawable` to `Color.TRANSPARENT` (reversibly restores alpha 255 when disabled).
- **Full-color adaptive icons in status bar & notifications**: Removes monochrome tinting and resolves full-color app drawables.
- **Right-side status bar clock**: Reparents SystemUI's `clock` view into `status_bar_end_side_content` and clears inherited left padding/minWidth.
- **Remove privacy indicator right padding**: Collapses reserved blank end-side padding while keeping the active green camera/mic dot visible.
- **Wi-Fi 4 / 5 / 6 / 6E / 7 status icons**: Uses `ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)` (zero deprecated `connectionInfo` calls) and hooks both `StatusBarWifiView` and `ModernStatusBarWifiView` / `ImageView.setImageDrawable`.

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
