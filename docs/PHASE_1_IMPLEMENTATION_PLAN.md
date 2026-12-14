# Orbit Launcher — Phase 1: Critical Bug Fixes & 120Hz Performance Foundation

> **Status:** Completed & Verified (64/64 JVM unit tests passing, full debug APK compilation verified)
> **Scope:** Phase 1 only. Phases 2–4 are deferred for follow-up commits.

---

## Core Project Constraints (For Future AI Assistants)

- **Target Distribution:** Personal sideloaded Pixel daily driver (all Pixel power-user capabilities preserved: Accessibility lock, Notification Listener, Screenshot Watcher, `QUERY_ALL_PACKAGES`).
- **UI Architecture:** **100% pure Android Views** (do NOT introduce Jetpack Compose) for deterministic 120Hz frame pacing.
- **Privacy Posture:** **Strict zero-INTERNET offline guarantee** (`android.permission.INTERNET` `tools:node="remove"` must remain untouched).
- **Deferred Roadmap:**
  - **Phase 2:** Material You themed icons, auto-monochrome icon synthesis, wallpaper parallax, folder open/close morph transitions.
  - **Phase 3:** Modular decomposition of large View/Activity classes (`LauncherActivity`, `HomeCockpitView`, `CommandPaletteOverlay`, `SettingsActivity`).
  - **Phase 4:** Next-level launcher features & gestures (Command Palette power tools, drawer-to-home drag, pinned deep-link shortcuts, extra gestures).

---

## 1. Phase 1 Problems Solved

### A. Concurrency, Persistence & Crash Fixes
1. **Cold-Start Storage Race & Out-of-Order Saves**
   - Added `OrbitStorageBackend` abstraction + `CompletableDeferred` cold-start hydration barrier (`awaitLoaded()`) and single-consumer FIFO `Channel<WriteCommand>(Channel.UNLIMITED)` in `OrbitStore`.
   - Pre-load mutations now queue behind initial DataStore hydration so they never overwrite persisted state with empty defaults or get clobbered by a late load; rapid mutations commit in strict FIFO order.
   - Moved Settings backup export/import stream I/O onto `Dispatchers.IO` with bounded UTF-8 reading (`MAX_BACKUP_BYTES = 2 MB`), version validation (`CURRENT_VERSION = 1`), and page clamping in `OrbitBackupManager` & `SettingsActivity`.

2. **Spring Physics Tag Crash & Reopen Visibility Glitch**
   - Added 15 dedicated `R.id.orbit_spring_*` resource IDs in `res/values/ids.xml` and mapped each `DynamicAnimation.ViewProperty` explicitly in `SpringPhysics`, removing hash-derived View tag keys (`TAG_BASE + property.hashCode()`).
   - Guarded spring end listeners against cancellation (`!canceled` in `SpringPhysics.animateFloat`) and added `closing` state guards in `FolderOverlay`, `AppDrawerSheet`, `MindfulPauseOverlay`, and `CommandPaletteOverlay` so rapidly reopening an overlay mid-close never snaps it back to `GONE`.

3. **Smartspace Precision Timing & Missed State Transitions**
   - Added `CalendarSource.computeNextBoundaryMs()` including the **15-minute pre-meeting lead window** (`startMs - SmartspacePrioritizer.MEETING_NOW_LEAD_MS`), plus overlapping `refresh()` job cancellation.
   - Added `SmartspaceBoundaryScheduler` and lifecycle-gated exact boundary `Handler.postDelayed` wakeups + `ACTION_DATE_CHANGED` / `ACTION_TIME_CHANGED` / `ACTION_TIMEZONE_CHANGED` broadcast receiver in `SmartspaceEngine` covering 15-min meeting promotion, 3-min OTP expiry, 10-min Pixel Now Playing TTL, and local midnight date rollovers (zero wake locks / zero polling when inactive).

4. **System Integration & Hardware Edge Cases**
   - **Flashlight State Sync:** Added lazy singleton `CameraManager.TorchCallback` observer (`SystemCommands.ensureTorchObserver`) wired at startup in `OrbitApp` so Command Palette flashlight toggles always reflect true hardware state even after Pixel Quick Settings changes.
   - **App Catalog Stability:** Added `refreshLock` + `refreshJob?.cancel()` + `ensureActive()` in `AppCatalog`, fixed the redundant secondary profile classification fallback branch, exposed `activityInfoFor(key)`, and added `onPackagesChanged` cache-invalidation callback.
   - **Haptics Preference Enforcement:** Added centralized `OrbitUi.hapticsEnabled` + `OrbitUi.haptic(view, feedbackConstant)` synced from `OrbitStore` and wired across all interactive views.
   - **Multi-Window Safe Grid Sizing:** Updated `HomeCockpitView.computeSharedCellHeightPx()` to use measured container height with `onSizeChanged` re-layout hook instead of relying solely on raw display metrics.
   - **Cached Live Wallpaper Palette:** Added palette caching + `WallpaperManager.OnColorsChangedListener` subscription (`OrbitTheme.addWallpaperColorsListener` / `invalidateCache`) wired in `LauncherActivity` to eliminate repeated synchronous UI-thread wallpaper IPC.

### B. 120Hz Rendering & Latency Upgrades
1. **Zero-Churn Home Grid, Dock & Pager**
   - **Home Page Tile Pooling:** `HomeCockpitView` reuses existing `IconTileView` instances keyed by `item.id` instead of calling `removeAllViews()` and allocating fresh views on every layout update.
   - **In-Place Dock Updates:** `DockView` compares `lastDockSignature` before tearing down the dock row and pools `IconTileView`s, updating badges and drag alpha in place on badge/media/audio updates.
   - **Stable `ViewPager2` Adapter:** `LauncherActivity` uses a single persistent `OrbitPagerAdapter` (`setHasStableIds(true)` + `DiffUtil`) instead of recreating the adapter when pages change.
   - **Reusable Drawables:** `IconTileView` reuses ring, badge dot, remove badge, and merge highlight `GradientDrawable`s; `CommandPaletteOverlay.PaletteVH` reuses card and pill `GradientDrawable`s and pools recent-app `IconTileView`s.

2. **Priority, Zero-Flicker Icon Pipeline**
   - Upgraded `IconPipeline` to a two-lane `ThreadPoolExecutor` + `PriorityBlockingQueue` so visible UI `bind()` / folder icon loads (`PRIORITY_UI = 0`) preempt background `prewarm()` tasks (`PRIORITY_PREWARM = 1`).
   - Removed `setImageDrawable(null)` flicker on cache misses (retains existing drawable on same-app rebind; uses shared subtle placeholder on recycled views).
   - Eliminated per-icon `LauncherApps` IPC via `catalog::activityInfoFor` and wired `catalog.onPackagesChanged -> iconPipeline.invalidatePackages(...)`.

3. **Faster Command Palette & Settings Responsiveness**
   - Converted `CommandPaletteOverlay.PaletteAdapter` from `notifyDataSetChanged()` to `ListAdapter` + `DiffUtil.ItemCallback<SearchResult>`.
   - Parallelized `CommandPaletteEngine` async providers with `coroutineScope { map { async { ... } }.awaitAll() }` and a 70ms typing debounce.
   - Moved in-memory notification matching into the 0ms synchronous tier (`notificationSnapshotProvider`) and removed `NotificationSearchProvider` from the async list in `OrbitApp`.
   - Updated `SettingsActivity` focus mode and grid size controls to update UI in place instead of calling full `rebuildUi()`, and synced `AppDrawerSheet` `GridLayoutManager` span count to `prefs.gridColumns`.

---

## 2. Architecture Overview (Post-Phase 1)

```text
┌────────────────────────────────────────────────────────────────────────────┐
│                     UI & OVERLAY LAYER (Pure Android Views)                │
│  ┌────────────────┐  ┌────────────────┐  ┌───────────────┐  ┌───────────┐  │
│  │ Home Grid      │  │ Dock (Diffed   │  │ ViewPager2    │  │ Palette   │  │
│  │ (Keyed Pool)   │  │ In-Place Sync) │  │ (Persistent)  │  │ (DiffUtil)│  │
│  └───────┬────────┘  └───────┬────────┘  └───────┬───────┘  └─────┬─────┘  │
└──────────┼───────────────────┼───────────────────┼────────────────┼────────┘
           │                   │                   │                │
┌──────────▼───────────────────▼───────────────────▼────────────────▼────────┐
│                    PHASE 1 HARDENED CORE SERVICES                          │
│  ┌──────────────────────┐ ┌─────────────────────────┐ ┌─────────────────┐  │
│  │ Serialized OrbitStore│ │ Two-Lane IconPipeline   │ │ Safe Spring &   │  │
│  │ • Hydration Deferred │ │ • Visible > Prewarm     │ │ Haptics Layer   │  │
│  │ • FIFO Write Channel │ │ • Cached ActivityInfo   │ │ • Resource Tags │  │
│  │ • IO Backup Import   │ │ • Package Invalidation  │ │ • Cancel Guard  │  │
│  └──────────────────────┘ └─────────────────────────┘ └─────────────────┘  │
│  ┌──────────────────────┐ ┌─────────────────────────┐ ┌─────────────────┐  │
│  │ Smartspace Precision │ │ Parallel Palette Engine │ │ Cached Theme &  │  │
│  │ • 15m Lead Wakeup    │ │ • 0ms Notif Tier        │ │ Hardware State  │  │
│  │ • Midnight & TTL     │ │ • Debounced Parallel IO │ │ • TorchCallback │  │
│  │   Expiry Scheduler   │ │ • AppCatalog Cancel-Job │ │ • WallpaperBus  │  │
│  └──────────────────────┘ └─────────────────────────┘ └─────────────────┘  │
└────────────────────────────────────────────────────────────────────────────┘
```

---

## 3. Modified & Added Files

### Core, Storage, Physics & Theming
- `app/src/main/java/com/orbit/launcher/core/OrbitStore.kt` — `OrbitStorageBackend`, `CompletableDeferred` hydration barrier, FIFO `Channel` writer, `OrbitUi.hapticsEnabled` sync.
- `app/src/main/java/com/orbit/launcher/core/OrbitBackupManager.kt` — 2 MB payload ceiling, version & bounds validation.
- `app/src/main/java/com/orbit/launcher/core/SpringPhysics.kt` & `app/src/main/res/values/ids.xml` — Dedicated `R.id.orbit_spring_*` view tags and `!canceled` `onEnd` guard.
- `app/src/main/java/com/orbit/launcher/core/OrbitTheme.kt` — Cached palette resolution + `WallpaperManager.OnColorsChangedListener` bus.
- `app/src/main/java/com/orbit/launcher/core/OrbitUi.kt` — Global `hapticsEnabled` flag + `OrbitUi.haptic()` helper.

### App Catalog & Icon Pipeline
- `app/src/main/java/com/orbit/launcher/apps/AppCatalog.kt` — Overlapping refresh cancellation, `activityInfoFor()` cache, `onPackagesChanged` invalidation callback, Work/Private fallback cleanup.
- `app/src/main/java/com/orbit/launcher/apps/IconPipeline.kt` — Two-lane `PriorityBlockingQueue` executor (`UI > Prewarm`), zero-flicker cache-miss handling, cached `LauncherActivityInfo` lookup, package cache invalidation.
- `app/src/main/java/com/orbit/launcher/OrbitApp.kt` — Wired `IconPipeline` catalog lookup & invalidation, `SmartspaceEngine` context, 0ms notification snapshot provider, and startup `SystemCommands.ensureTorchObserver`.

### Workspace, Overlays & Settings
- `app/src/main/java/com/orbit/launcher/LauncherActivity.kt` — Persistent `OrbitPagerAdapter` with `DiffUtil` & stable IDs, wallpaper color listener lifecycle, centralized haptics.
- `app/src/main/java/com/orbit/launcher/workspace/HomeCockpitView.kt` — Keyed `tilePool` view reuse, measured container cell height + `onSizeChanged` re-layout, centralized haptics.
- `app/src/main/java/com/orbit/launcher/workspace/DockView.kt` — Signature-based in-place badge/state updates + `dockTilePool` reuse.
- `app/src/main/java/com/orbit/launcher/workspace/IconTileView.kt` — Reusable `GradientDrawable`s + centralized haptics.
- `app/src/main/java/com/orbit/launcher/workspace/FolderOverlay.kt`, `AppDrawerSheet.kt`, `MindfulPauseOverlay.kt` — Cancel-guarded `close()` animations, drawer span sync, centralized haptics.
- `app/src/main/java/com/orbit/launcher/workspace/EdgeAlphabetScrubber.kt`, `FeedPaneView.kt`, `WorkspaceDragController.kt`, `widgets/OrbitWidgetHost.kt`, `widgets/WidgetStackView.kt`, `smartspace/SmartspaceView.kt` — Routed haptic feedback through `OrbitUi.haptic()`.
- `app/src/main/java/com/orbit/launcher/SettingsActivity.kt` — `Dispatchers.IO` bounded backup import/export, in-place focus mode & grid size updates, centralized haptics.

### Smartspace & Command Palette
- `app/src/main/java/com/orbit/launcher/smartspace/CalendarSource.kt` — `computeNextBoundaryMs()` with 15-minute `MEETING_NOW_LEAD_MS` lead wakeup and refresh cancellation.
- `app/src/main/java/com/orbit/launcher/smartspace/SmartspaceEngine.kt` — `SmartspaceBoundaryScheduler` + lifecycle-gated boundary wakeup timer + date/time/timezone `BroadcastReceiver`.
- `app/src/main/java/com/orbit/launcher/search/SystemCommands.kt` — `CameraManager.TorchCallback` per-camera torch state tracking.
- `app/src/main/java/com/orbit/launcher/search/CommandPaletteEngine.kt` — Debounced parallel `async`/`awaitAll` providers + 0ms synchronous notification search.
- `app/src/main/java/com/orbit/launcher/search/CommandPaletteOverlay.kt` — `ListAdapter` + `DiffUtil`, reused card/pill drawables, pooled recent tiles, cancel-guarded `close()`.

### Tests
- `app/src/test/java/com/orbit/launcher/Phase1ReliabilityTest.kt` — Added unit tests for `OrbitStore` cold-start hydration queuing & strict FIFO persistence, `OrbitBackupManager` safety bounds, `SmartspaceBoundaryScheduler` lead/OTP/song/midnight wakeups, and `CommandPaletteEngine` parallel execution + 0ms notification search.
- `app/src/test/java/com/orbit/launcher/HomeDragMathTest.kt` — Consolidated unique tests from duplicate `core/HomeDragMathTest.kt` (duplicate deleted).

---

## 4. Verification
- `./gradlew :app:testDebugUnitTest` — **64 tests completed, 0 failed**.
- `compile_applet` (debug APK build) — **Succeeded**.
