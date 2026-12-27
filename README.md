# Orbit Launcher

A fast, zero-battery-overhead, privacy-first, **free & sideload-only** Android launcher engineered for **all Android 13+ phones** (Samsung One UI, Xiaomi HyperOS/MIUI, OnePlus OxygenOS, Oppo ColorOS, Vivo FuntouchOS, Motorola, Nothing OS, Sony Xperia, and Google Pixel) using pure Android Views, Material 3 Expressive design tokens, and adaptive 60–120Hz `SpringAnimation` physics (`minSdk 33`, `targetSdk 35`).

## Highlights
- **Universal Android Phone Adaptation**: Adaptive phone metrics from compact (`360dp`) to ultra (`440dp+`) screens, safe handling for 3-button and gesture navigation, curved-edge insets, OEM-aware hardware blur & frosted-scrim tiering, live-wallpaper depth guard, non-adaptive legacy icon normalization, and cloned/dual-messenger app support.
- **Curated Themes & Universal Routing**: Material You dynamic color plus 5 signature Orbit Accent Seeds (**Cobalt**, **Sage**, **Terracotta**, **Slate**, **Amethyst**), Home Label Contrast auto-detection/overrides, Haptic Intensity tuning, universal Dock search providers (Orbit Palette, Google, DuckDuckGo, Brave, Startpage, System), and universal Weather/Assistant routing.
- **Smartspace & Live Cockpit**: Calendar agenda + 1-tap meeting links, active media controls, Bluetooth/Cast 1-tap audio output switching, accessory batteries, priority OTP/pickup code cards, **Smart Parked Car**, **Before You Leave Departure Brief**, and **Instant Place Cards** (using foreground-only passive location and zero-polling observers).
- **Edge Flick & Clipboard Tools**: System overlay handle (`SYSTEM_ALERT_WINDOW`) with `<=200dp` Android gesture-exclusion safety, curved-edge inset awareness, inline search, Multi-Paste Queue, Floating Pin Cards, link-tracker cleaning, offline QR preview, and Edge Cmd+Tab via Usage Access.
- **Power Tools (All Unlocked)**: Optional Accessibility global actions (screen lock, notification shade, quick settings, recents, screenshot, split-screen nudge, compulsive-check guard), automatic Screenshot Watcher & Radar, and pocket-safe Keep-Active presence service — all included with zero paywalls, zero subscriptions, and zero ads.
- **Raycast-Style Command Palette**: Instant app search, aliases, `/` slash commands (`/focus`, `/torch`, `/lock`, `/page N`, `/edit`, `/backup`, `/qs`, `/screenshot`), multi-profile app dynamic shortcuts with 1-tap Pin, offline math/units/cross-timezone/percentage/tip/date/epoch tools, opt-in Google suggestions & ECB currency conversion, Quick Capture (`n ` / `t `), and a foreground-only **Clipboard Vault**.
- **Spatial Editing & Flagship Widget Studio**: `300ms` icon-anchored quick popups with drag-away anytime, zoomed-out (`0.88×`) Edit Mode with Undo/Redo, Page Manager carousel, Multi-Select Batch actions, Tap-to-Move placement, `2×2` Large Folders, Smart Widget Stacks with inline **Smart Rotate** & **Next in Stack**, and `48dp` 4-edge + 2D corner Resize Studio.
- **Searchable Settings Hub, Starter Presets & Device Health**: Live fuzzy Settings search with jump-to-row pulse highlights, one-tap **Clean Orbit**, **Compact One-Hand**, **Focus & Calm**, and **Power Cockpit** presets with diff preview & Undo, zero-permission **Device Compatibility & Battery Health** OEM guides, and clear local-first permission disclosures.
- **Mindful Focus & Portable Backups**: `All` / `Work` / `Personal` / `Evening` badge filters, Catch-Up Notification Digest, per-app Mindful Pause breathing check-in, Keystore-encrypted Private Vault notes (`IME_FLAG_NO_PERSONALIZED_LEARNING` + 4,000-char limit), and `.orbit.json` backup export/restore.

## Privacy & Battery Design
- **Strictly lifecycle-gated work**: Zero background polling loops, zero `WorkManager`, zero `ACCESS_BACKGROUND_LOCATION`, zero `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, zero active `requestLocationUpdates` calls, and zero analytics/telemetry/billing SDKs.
- **Opt-in network calls only**: Weather and Google Search Suggestions / ECB FX are off by default; when enabled by the user, only explicit, coarse-rounded (`~1.1 km`) HTTPS requests run while interactive.
- **Local-only data**: Private Vault notes are excluded from plaintext `.orbit.json` exports and encrypted at rest via Android Keystore (`AES-256-GCM`).

## Build & Test
```bash
# Run JVM & Robolectric unit tests + assemble debug APK
./gradlew testDebugUnitTest assembleDebug --console=plain

# Run Android lint checks
./gradlew lintDebug --console=plain

# Build R8-shrunk release APK (optional signing via ORBIT_KEYSTORE_* env/props)
./gradlew assembleRelease --console=plain
```

### Versioning & Release Signing
Override version metadata via Gradle properties or environment variables:
- `orbitVersionCode` / `ORBIT_VERSION_CODE`
- `orbitVersionName` / `ORBIT_VERSION_NAME`

Optional release signing reads:
- `ORBIT_KEYSTORE_PATH`
- `ORBIT_KEYSTORE_PASSWORD`
- `ORBIT_KEY_ALIAS`
- `ORBIT_KEY_PASSWORD`

## Documentation
- [Architecture Overview](docs/ARCHITECTURE.md)
- [Contributing Guide](CONTRIBUTING.md)

## Historical Design Notes
Early milestone planning notes archived for reference:
- [Milestone 1: Reliability & 120Hz Foundation](docs/archive/PHASE_1_IMPLEMENTATION_PLAN.md)
- [Milestone 2: Expressive Theme & Material You Polish](docs/archive/PHASE_2_IMPLEMENTATION_PLAN.md)
- [Milestone 3: Coordinator Modularization](docs/archive/PHASE_3_IMPLEMENTATION_PLAN.md)
- [Milestone 4: Power Features & Gestures](docs/archive/PHASE_4_IMPLEMENTATION_PLAN.md)
- [Milestone 5: Spatial Editing & Widget Studio](docs/archive/PHASE_5_IMPLEMENTATION_PLAN.md)
- [Milestone 6: Precision Edit Carousel & Drag Mechanics](docs/archive/PHASE_6_IMPLEMENTATION_PLAN.md)
- [Milestone 7: Thumb-First Drawer & Predictions](docs/archive/PHASE_7_IMPLEMENTATION_PLAN.md)
- [Milestone 8: Contextual Smartspace & Keep-Active](docs/archive/PHASE_8_IMPLEMENTATION_PLAN.md)
