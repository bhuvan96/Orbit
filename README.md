# Orbit Launcher

A fast, battery-zero, offline-first Android launcher engineered specifically for Pixel devices using pure Android Views and 120Hz `SpringAnimation` physics.

## Highlights
- **Smartspace & Live Cockpit**: Calendar agenda + 1-tap meeting links, active media controls, Bluetooth/Cast 1-tap audio output switching, accessory batteries, and priority OTP/notification cards.
- **Raycast-Style Command Palette**: Instant app search, aliases, offline math/units/timers/alarms, grouped notification search with Android summarization, Google Web/Voice/Lens triggers, Quick Capture (`n ` / `t `), and a foreground-only **Clipboard Vault**.
- **Spring Drag-and-Drop & Organization**: Continuous cross-screen, Home ↔ Dock ↔ Folder drag-and-drop with velocity/dwell-gated reflow, Cover Folders, per-icon Swipe-Down shortcuts, stacked widgets, and Pop-up Widgets.
- **Mindful Focus**: `All` / `Work` / `Personal` / `Evening` badge filters, per-app Mindful Pause breathing check-in, and `.orbit.json` backup export/restore.

## Privacy & Battery Design
- Zero `android.permission.INTERNET` and zero location permissions.
- Zero background polling timers or wake locks (strictly lifecycle-gated observers).

## Build & Test
```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew testDebugUnitTest assembleDebug --no-daemon
```

## Implementation Docs
- [Phase 1: Critical Bug Fixes & 120Hz Performance Foundation](docs/PHASE_1_IMPLEMENTATION_PLAN.md)

