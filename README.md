# Orbit Launcher

A fast, zero-battery-overhead, privacy-first Android launcher engineered for Pixel devices using pure Android Views, Material 3 Expressive design tokens, and 120Hz `SpringAnimation` physics (`minSdk 33`, `targetSdk 35`).

## Highlights
- **Smartspace & Live Cockpit**: Calendar agenda + 1-tap meeting links, active media controls, Bluetooth/Cast 1-tap audio output switching, accessory batteries, priority OTP/pickup code cards, **Smart Parked Car**, **Before You Leave Departure Brief**, and **Instant Place Cards** (using foreground-only passive location and Android's zero-permission Photo Picker).
- **Edge Flick & Clipboard Tools**: System overlay handle (`SYSTEM_ALERT_WINDOW`) with inline search, Multi-Paste Queue, Floating Pin Cards, link-tracker cleaning, offline QR preview, and Edge Cmd+Tab via Usage Access.
- **Raycast-Style Command Palette**: Instant app search, aliases, `/` slash commands (`/focus`, `/torch`, `/lock`, `/page N`, `/edit`, `/backup`, `/qs`, `/screenshot`), multi-profile app dynamic shortcuts with 1-tap Pin, offline math/units/cross-timezone/percentage/tip/date/epoch tools, opt-in Google suggestions & ECB currency conversion, Quick Capture (`n ` / `t `), and a foreground-only **Clipboard Vault**.
- **Spatial Editing & Flagship Widget Studio**: `300ms` icon-anchored quick popups with drag-away anytime, zoomed-out (`0.88×`) Edit Mode with Undo/Redo, Page Manager carousel, Multi-Select Batch actions, Tap-to-Move placement, `2×2` Large Folders, Smart Widget Stacks with inline **Smart Rotate** & **Next in Stack**, and `48dp` 4-edge + 2D corner Resize Studio.
- **Searchable Settings Hub & Starter Presets**: Live fuzzy Settings search with jump-to-row pulse highlights, one-tap **Clean Pixel**, **Focus & Calm**, and **Power Cockpit** presets with diff preview & Undo, and prominent Play-compliant permission disclosures.
- **Mindful Focus & Portable Backups**: `All` / `Work` / `Personal` / `Evening` badge filters, Catch-Up Notification Digest, per-app Mindful Pause breathing check-in, Private Vault notes (`IME_FLAG_NO_PERSONALIZED_LEARNING` + 4,000-char limit), and `.orbit.json` backup export/restore.

## Play Store Edition vs. Sideloaded (Full) Edition

Orbit distributes two builds from a single codebase controlled by `-PorbitEdition=play` vs. the default `full` edition:

| Capability / Permission | Play Edition (`-PorbitEdition=play`) | Full / Sideload Edition (Default) |
| :--- | :--- | :--- |
| Home Grid, Dock, Large Folders, Smart Widget Stacks | Included | Included |
| Smartspace, Parked Car, Departure Brief, Place Cards (`ACCESS_FINE_LOCATION` foreground-only) | Included | Included |
| Edge Flick Overlay, Floating Pins, Multi-Paste Queue (`SYSTEM_ALERT_WINDOW`) | Included | Included |
| Direct Dial (`CALL_PHONE` opt-in, `ACTION_DIAL` fallback) & Usage Access (`PACKAGE_USAGE_STATS`) | Included | Included |
| Notification Access (`OrbitNotificationListener`) & `QUERY_ALL_PACKAGES` (Home App Visibility) | Included (with prominent disclosure) | Included |
| Accessibility Global Actions (Lock Screen, Split-Screen Nudge, Global Screenshot, Screen-Capture Pass, Compulsive-Check Guard) | Stripped | Included (`Power Tools`) |
| Automatic Screenshot Watcher & Pickup/Screenshot Radar (`READ_MEDIA_IMAGES` / `MANAGE_MEDIA`) | Stripped (uses Android Photo Picker) | Included (`Power Tools`) |
| Pocket-Safe Keep-Active Service (`FOREGROUND_SERVICE_SPECIAL_USE` / `WAKE_LOCK`) | Stripped | Included (`Power Tools`) |

## Privacy & Battery Design
- **Strictly lifecycle-gated work**: Zero background polling loops, zero `ACCESS_BACKGROUND_LOCATION`, zero active `requestLocationUpdates` calls, and zero analytics/telemetry SDKs.
- **Opt-in network calls only**: Weather and Google Search Suggestions / ECB FX are off by default; when enabled by the user, only explicit, coarse-rounded (`~1.1 km`) HTTPS requests run while interactive.
- **Zero Play-restricted APIs in Play builds**: `-PorbitEdition=play` removes Accessibility, broad media storage (`READ_MEDIA_IMAGES` / `MANAGE_MEDIA`), and `FOREGROUND_SERVICE_SPECIAL_USE` at manifest-merge time via [`src/play/AndroidManifest.xml`](app/src/play/AndroidManifest.xml).

## Build & Test
```bash
# Default Full / Sideload Edition (debug APK + full JVM suite)
JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew testDebugUnitTest assembleDebug --console=plain

# Google Play Edition (stripped manifest + Play-verified JVM suite)
JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew testDebugUnitTest assembleDebug -PorbitEdition=play --console=plain

# Play Store Release AAB
JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew bundleRelease -PorbitEdition=play --console=plain
```

## Documentation
- [Architecture Overview](docs/ARCHITECTURE.md)
- [Contributing Guide](CONTRIBUTING.md)
- [Google Play Release & Policy Checklist](docs/PLAY_STORE_RELEASE.md)

## Historical Design Notes
Early milestone planning notes archived for reference:
- [Milestone 1: Reliability & 120Hz Foundation](docs/PHASE_1_IMPLEMENTATION_PLAN.md)
- [Milestone 2: Expressive Theme & Material You Polish](docs/PHASE_2_IMPLEMENTATION_PLAN.md)
- [Milestone 3: Coordinator Modularization](docs/PHASE_3_IMPLEMENTATION_PLAN.md)
- [Milestone 4: Power Features & Gestures](docs/PHASE_4_IMPLEMENTATION_PLAN.md)
- [Milestone 5: Spatial Editing & Widget Studio](docs/PHASE_5_IMPLEMENTATION_PLAN.md)
- [Milestone 6: Precision Edit Carousel & Drag Mechanics](docs/PHASE_6_IMPLEMENTATION_PLAN.md)
- [Milestone 7: Thumb-First Drawer & Predictions](docs/PHASE_7_IMPLEMENTATION_PLAN.md)
- [Milestone 8: Contextual Smartspace & Keep-Active](docs/PHASE_8_IMPLEMENTATION_PLAN.md)
