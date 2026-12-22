# Orbit Launcher — Google Play Release Guide

This document defines the build commands, policy boundary, and Play Console declarations for the **Google Play Edition** (`-PorbitEdition=play`) alongside the default **Sideloaded / Full Edition**.

---

## 1. Build Commands

All commands run from the Orbit repository root (`Orbit/`). Default builds (with no flag) target the `full` edition so developer workflows remain unchanged.

| Goal | Command |
| :--- | :--- |
| **Play Release AAB (upload to Play Console)** | `./gradlew bundleRelease -PorbitEdition=play` |
| **Play Debug APK + Unit Tests** | `./gradlew testDebugUnitTest assembleDebug -PorbitEdition=play --console=plain` |
| **Full / Sideload Release APK** | `./gradlew assembleRelease` |
| **Full / Sideload Debug APK + Unit Tests** | `./gradlew testDebugUnitTest assembleDebug --console=plain` |

### Post-Build Merged Manifest Verification
After building Play Debug, inspect `app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml` to verify that high-rejection Play components and permissions are stripped:
- **Must be ABSENT in Play:**
  - `OrbitAccessibilityService`
  - `KeepActiveService`
  - `ScreenshotActionReceiver`
  - `ScreenshotDeleteActivity`
  - `android.permission.READ_MEDIA_IMAGES`
  - `android.permission.MANAGE_MEDIA`
  - `android.permission.FOREGROUND_SERVICE`
  - `android.permission.FOREGROUND_SERVICE_SPECIAL_USE`
  - `android.permission.WAKE_LOCK`
  - `android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` *(absent in BOTH Play and Full builds — Orbit's Device Compatibility & Battery Health guide uses standard App Info navigation instead)*
- **Intentionally PRESENT in Play:**
  - `android.permission.SYSTEM_ALERT_WINDOW` (opt-in Edge Flick, Floating Pins, Mindful Check-In)
  - `android.permission.ACCESS_FINE_LOCATION` (foreground-only, zero `ACCESS_BACKGROUND_LOCATION`)
  - `android.permission.CALL_PHONE` (opt-in Direct Dial with `ACTION_DIAL` fallback)
  - `android.permission.PACKAGE_USAGE_STATS` (opt-in Usage Access)
  - `android.permission.QUERY_ALL_PACKAGES` (Home/Launcher App Visibility)
  - `OrbitNotificationListener` (`BIND_NOTIFICATION_LISTENER_SERVICE`)
- **Universal OEM Device Compatibility:**
  - Verified across Android 13+ (API 33–35) phone OEMs including Samsung One UI, Xiaomi HyperOS/MIUI, OnePlus OxygenOS, Oppo ColorOS, Vivo FuntouchOS, Motorola, Nothing OS, Sony Xperia, and Google Pixel.
  - Zero new or restricted permissions added for OEM guides, cloned/dual-messenger profile detection, or universal weather/assistant routing.

---

## 2. Play Edition vs. Sideloaded Edition Capabilities

| Capability | Play Edition (`-PorbitEdition=play`) | Full / Sideload Edition (Default) |
| :--- | :--- | :--- |
| Core Launcher Grid, Dock, Large Folders, Smart Widget Stacks | Included | Included |
| Smartspace (Calendar, Media, Audio Output, Bluetooth, OTP/Pickup, Place Cards) | Included | Included |
| Edge Flick Drawer, Floating Pin Cards, Multi-Paste Queue, Edge Cmd+Tab | Included (via Overlay + Usage Access) | Included (+ Accessibility app-switch & Split-Screen) |
| Instant Place Cards (`ACCESS_FINE_LOCATION` foreground passive + Photo Picker) | Included | Included (+ Accessibility QR screen capture) |
| Command Palette Direct Dial (`CALL_PHONE` opt-in / `ACTION_DIAL` fallback) | Included | Included |
| Orbit Accessibility Service (Lock Screen, Split-Screen Nudge, Global Screenshot, Compulsive Guard) | Removed | Included |
| Screenshot Watcher & Radar (`READ_MEDIA_IMAGES` / `MANAGE_MEDIA`) | Removed | Included |
| Keep-Active Mode (`FOREGROUND_SERVICE_SPECIAL_USE` + `WAKE_LOCK`) | Removed | Included |

> **Policy Guardrail:** Never reference, promote, or link to external sideloaded APKs inside the Play Edition UI, strings, or Play Store listing.

---

## 3. Google Play Console Declarations Checklist

### A. App Content & Policy Declarations
1. **Query All Packages (`QUERY_ALL_PACKAGES` — App Visibility Declaration):**
   - **Declared Use Case:** *Home Screen / Device Launcher* (permitted core functionality).
   - **Justification:** Orbit Launcher is an Android Home (`CATEGORY_HOME`) application that inventories installed launchable apps to render the Home grid, App Drawer, Work/Private profile tabs, notification unread badges, and local Command Palette search.
   - **Data Handling:** The installed app list stays strictly on-device and is never transmitted off the device or shared with third parties.

2. **Usage Access (`PACKAGE_USAGE_STATS`):**
   - **Prompt Behavior:** Strictly opt-in; never requested at startup.
   - **Justification:** Powers optional Edge Cmd+Tab app history and Mindful Pause daily screen-time awareness completely on-device.

3. **Notification Listener (`BIND_NOTIFICATION_LISTENER_SERVICE`):**
   - **Prompt Behavior:** Strictly opt-in; users manually toggle Notification Access in Android Settings.
   - **Justification:** Surfaces unread notification dots, Smartspace priority alerts, delivery/ride Live Activities, OTP copy chips, and Quiet Digest grouping locally on-device without uploading notification contents.
   - **Play Policy Note:** `BIND_NOTIFICATION_LISTENER_SERVICE` requires a strong core-functionality justification during Play review, and is restricted under the **Google Play Creator Program** if you publish via that track.

4. **Foreground-Only Fine Location (`ACCESS_FINE_LOCATION`):**
   - **Zero Background Access:** `ACCESS_BACKGROUND_LOCATION` is **not** declared. Orbit never registers background location polling listeners.
   - **Justification:** Optional passive `getLastKnownLocation()` check while Orbit Home or Edge Flick is open to surface user-saved Instant Place Cards (memberships, passes) and Parked Car pins.

5. **Direct Calling (`CALL_PHONE`):**
   - **Justification:** Optional 1-tap dial shortcut for contact results inside Orbit's Command Palette; falls back to `ACTION_DIAL` if declined.

### B. Play Console Data Safety Form Matrix
Orbit includes **zero analytics SDKs, zero ad SDKs, zero crash reporters, and zero developer backend servers**.

| Data Type | Collected / Shared? | Purpose & Notes |
| :--- | :--- | :--- |
| **Installed Apps (`QUERY_ALL_PACKAGES`)** | Processed on-device only (Not collected/shared) | Core Home launcher functionality; exempt per Play Data Safety off-device definition, declared under App Visibility. |
| **Precise / Approximate Location** | Ephemeral / On-device only (Not stored on servers or shared) | Unless the user explicitly enables **Online Features → Weather**: only then are coordinates sent directly from device to Open-Meteo (`api.open-meteo.com`) when Home resumes to fetch weather forecast. User-controlled toggle (OFF by default). |
| **Calendar Events / Contacts / Photos (Photo Picker)** | Processed on-device only | User-initiated Smartspace calendar meetings, Command Palette contact search, and user-picked Place Card pass images. Zero server upload. |
| **Notifications / App Activity** | Processed on-device only | User-enabled Smartspace alerts, OTP chips, and Usage Access MRU/Mindful Pause. Zero telemetry. |
| **`.orbit.json` Layout & Prefs Backups** | Exported/imported strictly on user action | Manual, local-only Storage Access Framework file chosen by the user (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`). Never uploaded automatically. |
