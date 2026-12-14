# Orbit Launcher

A fast, battery-zero, offline-first Android launcher engineered specifically for Pixel devices using pure Android Views and 120Hz `SpringAnimation` physics.

## Highlights
- **Smartspace & Live Cockpit**: Calendar agenda + 1-tap meeting links, active media controls, Bluetooth/Cast 1-tap audio output switching, accessory batteries, and priority OTP/notification cards.
- **Raycast-Style Command Palette**: Instant app search, aliases, `/` slash commands (`/focus`, `/torch`, `/lock`, `/page N`, `/edit`, `/backup`, `/qs`, `/screenshot`), multi-profile app dynamic shortcuts with 1-tap Pin, offline math/units/cross-timezone/percentage/tip/date/epoch tools, grouped notification search, Google Web/Voice/Lens triggers, Quick Capture (`n ` / `t `), and a foreground-only **Clipboard Vault**.
- **Spatial Editing & Tactile Drag-and-Drop**: `300ms` icon-anchored quick popups with drag-away anytime, floating Top `Remove` / `App Info` / `Uninstall` drop pills while keeping the Dock visible, zoomed-out (`0.88×`) Edit Mode with 20-step Undo/Redo, **Page Manager** carousel (`Set Main`, reorder, add/delete), **Multi-Select Batch** move & folder grouping, **Tap-to-Move** precision placement, ColorOS-style **`2×2` direct-launch large folders**, continuous Drawer-to-Home & cross-screen drag, Cover Folders, 6 configurable Home gestures, and per-icon Swipe-Down shortcuts.
- **Flagship Widget Studio**: Categorized Widget Picker with Featured live-preview carousel & drag-out to Home, inline App-to-Widget picker inside app popups, direct long-press widget drag with live app auto-parting, drag widget onto widget to auto-stack, `48dp` 4-edge + 2D corner Resize Studio, and Pop-up Widgets.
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
- [Phase 2: Pixel Polish & Visual Cohesion](docs/PHASE_2_IMPLEMENTATION_PLAN.md)
- [Phase 3: Architecture Modularization & Testability](docs/PHASE_3_IMPLEMENTATION_PLAN.md)
- [Phase 4: Power Features & Gestures](docs/PHASE_4_IMPLEMENTATION_PLAN.md)
- [Phase 5: Spatial Editing, Tactile Drag-and-Drop & Flagship Widget Studio](docs/PHASE_5_IMPLEMENTATION_PLAN.md)


