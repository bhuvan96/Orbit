# Phase 8 Implementation Plan — Smartspace 2.0, Foreground-Aware Mindful Pause & Pocket-Safe Keep-Active

## Status
Completed and verified (143/143 JVM unit tests passing, debug APK compiled cleanly).

## Overview
Phase 8 upgrades Orbit around three daily-driver workflows while preserving Orbit's **strict zero-internet privacy guarantee** (`INTERNET` permission remains removed) and **zero screen-content reading** (`canRetrieveWindowContent="false"`):

1. **Smartspace 2.0 (Audit & Upgrade):** Remove both `"Orbit Ready"` and the redundant **OTP card** (since modern Android/Gboard already autofills and copies OTPs without returning to Home), add **zero-internet Temperature** extracted from on-device weather notifications positioned above or below the Day/Date line, add **configurable Top or Bottom (above Dock)** one-handed placement, and add high-signal local cards (Next Alarm, Charging ETA / Low Battery, Clock Timers & Calls, live Mindful & Keep-Active countdowns, relative meeting urgency, multi-notification stacking, page dots, and quick dismiss).
2. **Foreground-Aware Mindful Pause Timers:** Fix `"Open 5m"` / `"Open 15m"` so expiring timers reliably alert you **only if you are still in that app** via a **High-Priority Heads-Up Notification** (`Go Home` & `+5m`) plus **optional Auto-Return Home** with a calming `"Time's Up"` sheet — never interrupting you if you already closed the app earlier.
3. **Pocket-Safe Keep-Active Mode (e.g., Webex / Teams / Slack):** A timed presence engine (`10m / 15m / 30m / 60m`) combining **gentle micro-scroll engagement pulses** (so apps stay Green/Active instead of flipping Away), an **OLED pure-black Pocket Touch-Shield** (blocking 100% of pocket touches with deliberate 1.5s hold-to-unlock & proximity guard), and **real-world safety guards** (instant drop on incoming calls, auto-pause on app switch, OLED burn-in shift, low-battery cutoff at <= 15%, and **Auto-Lock Screen on Finish** so your phone locks safely inside your pocket at `0:00`).

---

## System Architecture

```text
  ┌─────────────────────────────────────────────────────────────────────┐
  │                 On-Device Signal Sources (Zero Internet)            │
  │  NotificationListener (Live Activities, Weather, Calls/Timers)      │
  │  CalendarSource · MediaSource · BluetoothBattery · AudioOutput      │
  │  LocalSystemSignalsSource (Next Alarm · Battery / Charging ETA)     │
  │  OrbitAccessibilityService (packageName-only foreground tracking,   │
  │    micro-scroll gesture dispatch, goHome & lockScreen — zero text)  │
  └───────────────────────────────┬─────────────────────────────────────┘
                                  ▼
  ┌─────────────────────────────────────────────────────────────────────┐
  │                 SmartspaceEngine & SmartspacePrioritizer            │
  │   Rank 0: Keep-Active Countdown · Mindful Active Timer              │
  │   Rank 1: Meeting Now (live countdown) · Live Activities · Timers   │
  │           & Ongoing Calls                                           │
  │   Rank 2: Active Media (Audio Output chip + Play/Pause)             │
  │   Rank 3: Priority Notifications (up to 2, quick-dismissable)       │
  │   Rank 4: Upcoming Event · Next Alarm (<12h)                        │
  │   Rank 5: Bluetooth Battery · Charging ETA / Low Battery (<=15%)    │
  │   Rank 6: Pixel Now Playing Song (10m TTL)                          │
  │   (No "Orbit Ready" or redundant OTP cards — pill collapses idle)   │
  └───────────────────────────────┬─────────────────────────────────────┘
                                  ▼
  ┌─────────────────────────────────────────────────────────────────────┐
  │             HomeCockpitView (Configurable Smartspace Slot)          │
  │  TOP Mode:    [Date + Temp + Smartspace Pill] → [Spacer] → [Grid]   │
  │  BOTTOM Mode: [Spacer] → [Grid] → [Date + Temp + Smartspace Pill]   │
  └─────────────────────────────────────────────────────────────────────┘

  Keep-Active Session Flow (Pocket & Desk Safe):
  ┌──────────────┐   Launch App + Bounded Dim WakeLock + OLED Touch-Shield
  │ Start 15m    ├────────────────────────────────────────────────────┐
  │ (e.g. Webex) │                                                    ▼
  └──────────────┘        ┌───────────────────────────────────────────────────┐
                          │ Every ~2 min (Pulse Cycle — visually stays BLACK):│
                          │ 1. Verify foreground pkg == Webex & no phone call │
                          │ 2. Toggle curtain touch-passthrough ON (~900ms)   │
                          │ 3. Dispatch gentle center micro-scroll (down/up)  │
                          │ 4. Re-lock curtain touch-blocking immediately     │
                          └───────────────────────┬───────────────────────────┘
                                                  ▼
     On 0:00 / Stop / Low Battery (<=15%):
     Remove Curtain → Release WakeLock → Go Home → Optional Auto-Lock Screen
```

---

## 1. Smartspace 2.0 Upgrades
- **Removed `"Orbit Ready"` & Redundant OTP Cards:** Eliminated the static idle fallback and lingering Home-screen OTP card; when zero contextual cards are active, the frosted pill collapses cleanly leaving only the crisp Date + Temperature header.
- **Zero-Internet Temperature (`WeatherNotificationParser`):** Extracts temperature (`°F` / `°C`) and condition from on-device weather notifications (Pixel Weather, Google Weather, Samsung Weather, Breezy Weather, AccuWeather, Weather Channel, Overdrop, Weawow, etc.) while rejecting non-weather numbers; caches reading for 6 hours across restarts; configurable **Below Date**, **Above Date**, or **Hidden**.
- **Configurable One-Handed Placement:** `SmartspacePosition` (`TOP` vs. `BOTTOM` above Dock) dynamically reorders `HomeCockpitView`'s layout slot for thumb reach.
- **New Local Signals & Polish:**
  - `LocalSystemSignalsSource`: strictly `onActive`/`onInactive`-gated `AlarmManager.nextAlarmClock` (<12h) and `ACTION_BATTERY_CHANGED` (Charging ETA / Low Battery <= 15%).
  - `OrbitNotificationListener`: captures Clock timers and ongoing calls (with IME channel filter fixed so `"timer"` channels are never dropped).
  - Live relative meeting countdowns (`Starts in 6m`, `Now • 14m left`), up to 2 distinct priority notifications, smooth page dot indicators, and 1-tap `×` / long-press notification dismiss.

---

## 2. Foreground-Aware Mindful Pause Timers
- **`MindfulTimerManager` & `MindfulTimerReceiver`:** Persists active 5m / 15m sessions and schedules `AlarmManager.setAndAllowWhileIdle` + in-process timer wakeups.
- **Smart Foreground Check:** `OrbitAccessibilityService` tracks `typeWindowStateChanged` package name only (`canRetrieveWindowContent="false"`). If you already left Instagram before the timer ends, Orbit clears silently without interrupting your current app.
- **Timer Expiration:** Fires a High-Priority Heads-Up Notification (`Go Home` and `+5 min` actions) and, when **Auto-Return Home on Timer End** is enabled in Settings, returns Home (`GLOBAL_ACTION_HOME`) and opens `MindfulPauseOverlay` in `"Time's Up"` mode.

---

## 3. Pocket-Safe Keep-Active Mode
- **2-Tap Launch (`KeepActiveLaunchSheet`):** Trigger from any app's long-press menu (`Keep Active…`) or Settings → Focus & Mindful Pause, with duration chips (`10m / 15m / 30m / 60m`) and toggles for Pocket Shield, Micro-Scroll Pulse, and Auto-Lock.
- **`PocketTouchShieldOverlay`:** Full-screen pure-black `#000000` overlay at `0.01f` brightness blocking 100% of pocket touches, guarded by the Proximity Sensor (`TYPE_PROXIMITY`), 1.5s deliberate Hold-to-Unlock, OLED burn-in text shift every 2 minutes, and ~900ms invisible touch-passthrough during micro-scroll pulses.
- **`KeepActiveService` & `KeepActivePolicy`:** Bounded `SCREEN_DIM_WAKE_LOCK` (`durationMs + 5s` hard cap), safe center-screen down-and-up micro-scroll via `OrbitAccessibilityService.dispatchSafeMicroScroll()`, instant curtain drop & pause on incoming calls, auto-pause on app switch, low-battery auto-stop (`<= 15%` unplugged), physical power-off safe teardown, and automatic Home return + optional screen lock at `0:00`.

---

## 4. Verification
- `Phase8SmartspaceMindfulKeepActiveTest` + updated `SmartspacePriorityTest` and `Phase1ReliabilityTest` (all 143 unit tests passing).
- Debug APK compiled cleanly; `AndroidManifest.xml` preserves `INTERNET tools:node="remove"` and `accessibility_service_config.xml` preserves `canRetrieveWindowContent="false"`.
