# Sigenergy Auto

An Android Auto dashboard for live SigenCloud solar, battery, house-load and grid telemetry.

## Features

- Native Android Auto `GridTemplate` dashboard
- Tappable Battery, Solar, House Load and Grid detail screens
- Smart Loads status screen
- SigenCloud station health, stale/offline detection and fault reporting
- Daily chart views with live refresh
- Phone settings for polling, offline back-off, theme and diagnostics
- Credentials-safe copy/share diagnostic report

## Requirements

- Android Studio with SDK 35
- JDK 17
- An Android Auto-compatible phone/head unit or emulator workflow
- A SigenCloud account

## Open in Android Studio

Open the `SigenergyAuto` folder as a Gradle project, wait for dependency sync, and run the `app` configuration.

## Build from PowerShell

```powershell
.\gradlew.bat assembleDebug
```

The installable APK is copied to:

```text
SigenergyAuto-debug.apk
```

## Install for testing

1. Connect the Android phone by USB.
2. Enable Developer Mode in Android Auto.
3. Enable unknown sources for the app.
4. Install `SigenergyAuto-debug.apk`.
5. Open the app on the phone, select the SigenCloud region, and sign in.

## APK

A debug APK is tracked for convenient sideloading: `SigenergyAuto-debug.apk`.

Debug builds are for testing and are not suitable for general Play Store distribution.

## Disclaimer

This is an unofficial client and uses undocumented SigenCloud web endpoints. API schemas, authentication and smart-load response fields may change.
