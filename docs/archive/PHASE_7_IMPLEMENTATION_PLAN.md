# Phase 7 Implementation Plan — Thumb-First Drawer, Reliable Search Intents, Smart Routine Predictions & Ultra-Efficiency Pass

## Executive Audit & Resolved Pain Points

Before Phase 7, daily search, app-launching ergonomics, and idle efficiency had four concrete gaps:
1. **Unresponsive Mic & Lens buttons in the bottom search bar**: Legacy deep links (`googleapp://lens` and unverified `RecognizerIntent.ACTION_WEB_SEARCH`) are silently dropped by modern Google App / Gemini builds without throwing an exception, preventing fallbacks from running, and `<queries>` lacked Lens, Translate, and Speech intents.
2. **Top-anchored App Drawer ergonomics**: The `"Search apps, math, commands…"` bar, profile tabs, and Frequent apps sat at the top bezel—forcing a full thumb stretch on tall phones—and tapping the drawer search bar launched a separate modal overlay instead of typing inline.
3. **Static launch-count frequency**: Frequent suggestions ignored time-of-day, weekday/weekend routines, and connected headphones/Bluetooth audio.
4. **Silent background & off-screen overhead**: Closed overlays (`AppDrawerSheet`, `PageManagerOverlay`, hidden `FeedPaneView`) recomputed and rebound on every Home badge/layout emission; `AudioOutputSource` kept full `MediaRouter2` discovery active even when no media was playing; `ScreenshotWatcher` registered a `MediaStore` observer even when disabled and spawned bursty concurrent IO queries; and `OrbitApp` lacked `onTrimMemory()` cache shedding.

Phase 7 addresses all four areas while keeping **100% of Orbit's existing features intact**.

---

## Architecture & Delivered Components

### 1. Verified Mic, Lens & Quick-Action Smart Intent Chains (`AndroidManifest.xml`, `GoogleSearchHelper.kt`, `DockView.kt`, `LauncherActivity.kt`)
- **Expanded `<queries>` Manifest Visibility**: Declared explicit package/intent queries for `com.google.ar.lens`, `com.google.android.apps.translate`, `RECOGNIZE_SPEECH`, `VOICE_COMMAND`, `ASSIST`, `MUSIC_SEARCH`, `google://lens`, and `https` while preserving Orbit's strict zero-`INTERNET` privacy guarantee.
- **Pure JVM-Testable `SearchIntentChainPlanner`**:
  - **Lens chain**: `STANDALONE_LENS_APP` → `GOOGLE_EXPORTED_LENS_ACTIVITY` → `GOOGLE_LEGACY_LENS_ACTIVITY` → `GOOGLE_LENS_URI` → `WEB_LENS_FALLBACK` → `CAMERA_FALLBACK`.
  - **Voice chain**: `GOOGLE_VOICE_ACTIVITY` → `GOOGLE_VOICE_WEB_SEARCH` → `SYSTEM_VOICE_COMMAND` → `SPEECH_RECOGNIZER_TO_PALETTE` (via `ActivityResultContracts.StartActivityForResult` piping spoken text directly into Orbit's Command Palette) → `GENERIC_VOICE_WEB_SEARCH` → `ORBIT_PALETTE_FALLBACK`.
  - Every step checks `PackageManager.resolveActivity` (`canResolve`) before firing so no tap ever silently dead-ends.
- **Ergonomic Dock Search Capsule**: Upgraded Mic, Google, Quick-Action (Lens/Song/Translate/etc.), and Settings buttons to `40×44dp`–`48dp` minimum touch targets inside `DockView.kt`.

### 2. Zero-Battery On-Device Smart Routine Predictor (`SmartAppPredictor.kt`, `OrbitStore.kt`, `AppLauncher.kt`, `DockView.kt`)
- **`SmartAppPredictor.kt`**: Pure on-device histogram engine tracking launches across 4 time-of-day windows (`Morning`, `Workday`, `Evening`, `Night`), weekday vs. weekend, and passive audio-connected state.
  - Bounded to `MAX_TRACKED_APPS = 60` with automatic exponential halving decay at `MAX_BUCKET_COUNT = 120` so habits adapt smoothly and storage stays under `4 KB`.
  - Elevates habitual audio/podcast apps when Bluetooth/wired audio is connected (`"Audio"` badge) and falls back cleanly to recents/counts on cold start.
- **`OrbitStore.kt` & `AppLauncher.kt`**: Persists histograms under `orbit_routine_stats_v1` inside the single atomic FIFO `recordLaunch()` write, wiring passive audio state from `AudioOutputSource` in `OrbitApp.kt`.
- **Unified Predictions**: Powers both the App Drawer's pinned Smart/Frequent strip and `DockResolver`'s dynamic dock slot.

### 3. Thumb-First Bottom App Drawer with Inline Instant Search (`AppDrawerSheet.kt`, `DrawerChromeRules.kt`, `BackNavigationCoordinator.kt`)
- **Bottom-Anchored Ergonomic Stack**:
  1. Slim top pull-down handle + full A–Z scrollable app grid + right-edge `EdgeAlphabetScrubber` in the upper viewport.
  2. **Pinned Compact Smart / Frequent Strip** (`★ Smart · Morning` / `★ Smart · Audio` / `★ Frequent`) directly above profile tabs, with pooled tiles supporting tap, long-press menu, swipe-up popup widget, and long-press drag-out to Home/Dock.
  3. **Pinned Profile Chips** (`Personal` / `Work` / `Private`) right above the search bar.
  4. **Bottom Inline Search Bar** (`"Search apps, math, commands…"`) with real interactive `EditText`, quick `/` slash-command trigger, inline clear (`×`) button, Settings shortcut, and smooth IME inset lifting above the keyboard.
- **Unified Inline Instant Search**: Reuses `CommandPaletteEngine`, `CommandPaletteAdapter`, and `CommandPaletteExecutor` directly inside `AppDrawerSheet` with bottom-stacked results (`reverseLayout = true`) so the #1 match sits directly above the thumb; keyboard Search/Go launches the top result immediately.
- **Two-Step Back Navigation (`DrawerChromeRules.kt` & `BackNavigationCoordinator.kt`)**: Pressing Back while searching clears the query and hides the keyboard first (without predictive drawer shrink); pressing Back again dismisses the drawer with Phase 6's monotonic zero-flash blur fade.

### 4. Deep Battery, Memory & Cold-Frame Optimization Pass (`AudioOutputSource.kt`, `SmartspaceEngine.kt`, `ScreenshotWatcher.kt`, `IconPipeline.kt`, `OrbitApp.kt`, `LauncherActivity.kt`, `WorkspaceActionsCoordinator.kt`, `AudioOutputSheet.kt`)
- **Demand-Gated `AudioOutputSource`**: Splits audio monitoring into a zero-radio passive `AudioDeviceCallback` mode on Home vs. full `MediaRouter2` + bonded Bluetooth discovery enabled only while media is actively playing (`setMediaDiscoveryActive`), Feed is open, or `AudioOutputSheet` is open (`setUiDiscoveryActive`).
- **Conditional & Debounced `ScreenshotWatcher`**: Dynamically registers/unregisters the `MediaStore` `ContentObserver` via `syncRegistration()` only when Screenshot Quick Actions are enabled and permitted, and coalesces rapid MediaStore write bursts into a single query via a `250ms` cancellable debounce job.
- **Lazy Closed-Overlay Deferral & Inset Deduplication**: `LauncherActivity` tracks dirty flags (`drawerDataDirty`, `pageManagerDirty`, `feedDataDirty`) so closed overlays skip list diffing and view binding until opened, and caches last-applied Home insets (`lastAppliedHomeTopInset`, `lastAppliedHomeReservedBottom`) to eliminate redundant layout passes.
- **Memory Trimming & Faster Cold Frames**:
  - `OrbitApp.onTrimMemory(level)` forwards memory pressure signals to `IconPipeline.trimMemory(level)` (halves LRU cache on `TRIM_MEMORY_UI_HIDDEN` / `RUNNING_LOW`; evicts on `RUNNING_CRITICAL` / `COMPLETE`).
  - `IconPipeline` scales to a 2-thread background pool on quad-core+ devices, paired with one-shot `Looper.myQueue().addIdleHandler` prewarming of predicted & first-viewport drawer icons.
  - `AppDrawerSheet.applyTheme` guards against unchanged palettes and replaces `notifyDataSetChanged()` with targeted `notifyItemRangeChanged(...)`.

---

## Privacy, Performance & Verification
- **Zero new Gradle dependencies** and **zero new Android permissions** (offline-first, zero `INTERNET`).
- **All existing Orbit features preserved** with zero feature cuts.
- **JVM Unit Tests**: `Phase7ThumbDrawerAndEfficiencyTest.kt` covers `SearchIntentChainPlanner` (Lens & Voice priority chains), `SmartAppPredictor` (time buckets, weekday/weekend, audio boost, 60-app cap & decay), `DockResolver` routine integration, `DrawerChromeRules` browse vs. inline search & two-step Back behavior, and `OrbitStore` routine stats persistence & hydration (`128` total unit tests passing).
