# Orbit Launch

A minimal Android home-screen launcher with a **radial honeycomb** app layout:
hex-spiral packing, free 2D pan/fling, fish-eye focus, and pinch-to-zoom of the whole cluster.

Not affiliated with Apple Inc. No Apple trademarks or branding are used in the product name or UI.

## Features

- Honeycomb home (the only layout) — Settings is a center tile in the spiral
- Pinch / double-tap whole-cluster zoom; Settings slider for icon packing closeness
- Search, website shortcuts, hide apps, work-profile badges support
- Icon shape (round / square / hexagon / original) and icon zoom
- Transparent system bars; optional status-bar hide (swipe to peek)

## Tech

- Kotlin, single-module Android app (`app/`)
- `LauncherApps` + `UserManager` for installed activities across profiles
- Custom `HoneycombView` for the home surface

## Requirements

- Android 7.0 (API 24) or higher
- Set as the default home app (Settings → Apps → Default apps → Home app)

## Building

```
./gradlew assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

## Package

- Application ID: `com.oneandonly.orbitlaunch`
- Display name: **Orbit Launch**
