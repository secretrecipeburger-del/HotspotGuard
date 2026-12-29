# HotspotGuard

An ultra-lightweight, offline-first Android app (**~87 KB**, zero external dependencies, zero ads, zero trackers) to inspect Wi-Fi devices connected to your mobile hotspot and block unwanted clients.

## Download APK

- **[Download HotspotGuard-v1.1.0.apk (Latest Direct Link)](https://github.com/secretrecipeburger-del/HotspotGuard/raw/refs/heads/main/releases/HotspotGuard-v1.1.0.apk)** (~87 KB, Android 7.0+ / API 24–35)

## Features

- **Connected Hotspot Device Details**
  - Custom nickname & note (saved locally)
  - IP Address & MAC Address (when exposed by Android)
  - Offline OUI manufacturer / vendor detection (Apple, Samsung, Xiaomi, OnePlus, OPPO/Realme, Vivo, Google, Intel, Dell, HP, Lenovo, Raspberry Pi, Espressif IoT, etc.)
  - Hostname, interface (`swlan0` / `ap0` / `wlan1`), reachability state, ping latency (ms), first seen / last seen timestamps
  - Randomized / private MAC indicator
  - Live search and filter chips (`All`, `Online`, `Trusted`, `Blocked`)
  - Manual **Ping Test**, **Copy IP**, **Copy MAC**, and **JSON History Export**
- **Two-Mode Honest Blocking Engine**
  - **Rooted devices:** Applies validated `iptables` `DROP` rules across `FORWARD`, `INPUT`, and `OUTPUT` tagged with `HotspotGuard` so unblocking or clearing rules never touches unrelated system rules.
  - **Non-root devices:** Android restricts third-party apps from reading `/proc/net/arp` or modifying SoftAP firewall rules directly. HotspotGuard adds blocked clients to a persistent **Watchlist** (alerts immediately when seen/reconnected), copies the MAC/IP, and opens your phone's native Hotspot Settings in one tap with manufacturer-specific steps (`Xiaomi/Redmi/Poco`, `Samsung`, `OnePlus/Realme/OPPO`, `Vivo/iQOO`, `Google Pixel`).
- **Optional Background Monitor**
  - Lightweight foreground service with configurable refresh interval (`5s`, `10s`, `30s`, `Manual`)
  - Separate notification toggles for **New Unknown Device** and **Blocked / Watchlist Device**
- **Sample Data Preview Mode**
  - Explicit `DEMO` mode (off by default) so you can preview the full UI even when hotspot is off.

## Build Instructions

### Option 1: Fast Offline SDK Build (~5 seconds, no Maven downloads)
```bash
bash build-apk.sh
```

### Option 2: Gradle / Android Studio
```bash
gradle assembleDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`

Install via ADB:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
