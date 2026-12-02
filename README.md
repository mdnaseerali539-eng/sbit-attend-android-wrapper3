# SBIT Attend — Native Android App Wrapper (`.apk`)

This folder contains the complete native Android Studio Kotlin project (`edu.sbit.attendance`) that wraps the live SBIT Smart Attendance portal and enforces **OS-level anti-spoofing** via `window.SBITNativeSecurity`:

- **Developer Options OFF Check**: Reads `Settings.Global.DEVELOPMENT_SETTINGS_ENABLED`. If Developer Options is turned ON, entry into the app is immediately blocked until turned OFF.
- **Installed Mock-Location App Blocker (LocaEdit, Fake GPS, etc.)**: Scans `PackageManager` for any non-system app requesting `android.permission.ACCESS_MOCK_LOCATION` or matching known GPS-spoofing packages/names (including `LocaEdit`, `Fake GPS`, `GPS Emulator`, `Fly GPS`, `Lockito`, etc.). Access stays blocked until those apps are uninstalled.
- **OS Mock Location Flag**: Checks `Location.isMock()` / `isFromMockProvider()` directly on Android location fixes.
- **OS VPN Interface Check**: Checks `ConnectivityManager` `NetworkCapabilities.TRANSPORT_VPN`.

## How to Build the `.apk` in Android Studio

1. Download/open the **`android-wrapper/`** folder inside **Android Studio** (`File -> Open... -> select android-wrapper`).
2. Let Gradle sync finish (uses Android SDK 35, minSdk 24, Java 17).
3. Verify the target portal URL in `app/src/main/res/values/strings.xml` (`sbit_portal_url`) matches your deployed app URL.
4. Click **Build → Build Bundle(s) / APK(s) → Build APK(s)** (or **Build → Generate Signed Bundle / APK...** for release distribution).
5. Install the generated `.apk` (`app/build/outputs/apk/debug/app-debug.apk` or signed release APK) on student Android phones.
