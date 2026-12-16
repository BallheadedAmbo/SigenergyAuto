# Sigenergy Auto

[![Download APK](https://img.shields.io/github/v/release/Jemouten/SigenergyAuto?label=download%20APK&logo=android&color=success)](https://github.com/Jemouten/SigenergyAuto/releases/latest)
[![Build with Gradle](https://img.shields.io/badge/build-Gradle-4285F4?logo=gradle&logoColor=white)](#building)

An unofficial Android Auto dashboard for live SigenCloud solar, battery, house-load and grid telemetry.

It provides a glanceable native Android Auto dashboard, tappable metric detail screens and a read-only Smart Loads view — keeping the useful status out of the phone UI and in the car.

<p align="center">
  <img src="docs/screenshot-home.png" alt="Sigenergy Auto Android Auto dashboard" width="720">
</p>

## What it shows

### Home dashboard

The home screen is a native Android Auto `GridTemplate` with four tappable tiles:

- **Battery** — SOC and estimated stored kWh
- **Solar** — live generation
- **House Load** — live household consumption
- **Grid** — import or export direction and power

The template title reports station freshness:

- `Live`
- `Stale · Xm ago`
- `Offline · Xm ago`
- `Fault · <reason>`

Metric icons also change colour to make offline or fault state visible at a glance.

### Detail screens

Each dashboard tile opens a dedicated `PaneTemplate` detail screen:

- Battery level today
- Solar production today
- House Load today
- Grid export/import today

The charts show the latest, peak and daily summary values. House Load is always displayed as a positive magnitude, because SigenCloud reports it using a negative live power-flow convention.

### Smart Loads

The **Smart Loads** action opens a read-only list of configured loads. It shows:

- Running or idle state
- Live power where SigenCloud provides it
- Today's consumption
- Multiple loads in paged rows

Smart Load control is intentionally not added to the driving screen.

## Data and health handling

- Live telemetry is fetched from the regional SigenCloud web API.
- Daily kWh totals come from SigenCloud's statistics/energy endpoint rather than from summing power samples.
- Battery charge/discharge totals come from the daily energy summary.
- House Load chart values use absolute power magnitude.
- Grid import/export series are corrected using daily energy totals when the two feeds disagree.
- Station fault detection checks status and alarm fields using recognised offline/fault keywords.
- Stale data is detected independently of station health.

## Install the APK

Download **`SigenergyAuto-debug.apk`** from the [latest release](https://github.com/Jemouten/SigenergyAuto/releases/latest), or use the APK included in this repository.

The app must be installed in a way Android Auto accepts. On supported phones, a normal sideload may need to be made to look like a Play-installed app.

For Android Auto, the APK should normally be installed through an app installer such as [UnknownAuto](https://github.com/GitMag/UnknownAuto) or **King Installer**, with **root** or **Shizuku** access where required. This marks the install with the Google Play installer identity that Android Auto checks for, allowing Car App Library apps to appear in the car instead of being hidden as ordinary sideloads.

### First setup

1. Install and open **Sigenergy Auto** on the phone.
2. Select the SigenCloud region.
3. Enter the same email and password used by the mySigen app.
4. Tap **Sign In & Test Feed**.
5. Open Android Auto and launch Sigenergy Auto.

The app is not affiliated with, endorsed by or supported by Sigenergy or SigenCloud.

## Phone Settings

The phone-only Settings screen keeps diagnostics and preferences away from the Android Auto dashboard.

Available settings:

- **Refresh frequency** — 10, 15, 30 or 60 seconds
- **Poll less often while offline** — backs off to at least one minute during failures or stale data
- **Phone theme** — system, light or dark
- **Usable battery capacity** — optional kWh fallback for the battery tile
- **Copy diagnostic** — copies a credential-safe report
- **Share diagnostic** — shares the report through Android's share sheet
- **Version and station information**
- **Restore default settings**

Diagnostics redact passwords, tokens, station IDs, serial numbers and device identifiers. Review reports before sharing them publicly.

## Building

### Requirements

- Android Studio
- Android SDK 35
- JDK 17
- Gradle wrapper included in the repository

### Android Studio

Open the repository folder, allow Gradle sync to finish, then build or run the `app` configuration.

### Command line

Windows:

```powershell
.\gradlew.bat assembleDebug
```

macOS/Linux:

```bash
./gradlew assembleDebug
```

The debug APK is created at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

The Gradle task also copies it to:

```text
SigenergyAuto-debug.apk
```

## Repository layout

```text
app/src/main/java/com/example/sigenergyauto/
  MainActivity.kt                 Phone sign-in, test and status UI
  SettingsActivity.kt             Phone-only settings and diagnostics
  car/                            Android Auto templates and chart rendering
  data/                           SigenCloud API, parsing and repository logic

app/src/main/res/drawable/        Battery, solar, house, grid and smart-load icons
SigenergyAuto-debug.apk           Installable debug build
README.md                         This document
```

## Android Auto display behaviour

Android Auto host applications control final grid spacing, item count and detail-screen layout. The app cannot force a 2×2 grid or a full-width custom chart through the Android for Cars templates. The app intentionally uses native templates, keeps all four metrics tappable and avoids custom non-tappable dashboard tiles.

## Privacy

Sigenergy Auto sends SigenCloud credentials and API requests only to the regional SigenCloud endpoints configured in the app. Credentials are stored locally on the phone. The app does not currently use analytics or third-party trackers.

Only share diagnostic reports after checking their contents.

## API compatibility

SigenCloud's web API is undocumented and may change between regions or app releases. Smart Load response fields and station capacity fields are especially version-dependent; the app uses conservative fallbacks where possible.

## Contributing

Issues and pull requests are welcome. Please include:

- Android phone model and Android version
- Android Auto or automotive head-unit version
- SigenCloud region
- The `Copy diagnostic` output, after removing anything you consider private
- Screenshots if the problem is visual

Do not include SigenCloud passwords or access/refresh tokens in an issue.

## Disclaimer

This is an unofficial independent application. It is not affiliated with, endorsed by or supported by Sigenergy, SigenCloud or Google. The app is supplied for testing and personal use as a best-effort implementation of undocumented SigenCloud endpoints.

## License

Add a license file before publishing publicly. A permissive option for an independent Android app is the MIT License.
