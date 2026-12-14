# Orbit Launcher — Phase 2: Android 17 Flagship Polish, Material 3 Expressive & Android 18 Readiness

> **Status:** Completed & Verified (74/74 JVM unit tests passing, full debug APK compilation verified)
> **Scope:** Full Phase 2 visual, motion, and Android 16–18 platform polish + 4 Phase 1 post-review reliability/performance tightenings. Phases 3–4 remain deferred for follow-up commits.

---

## Core Project Constraints (For Future AI Assistants)

- **Target Distribution:** Personal sideloaded Pixel daily driver running **Android 17 (API 37)** and ready for upcoming **Android 18** (all Pixel power-user capabilities preserved: Accessibility lock, Notification Listener, Screenshot Watcher, `QUERY_ALL_PACKAGES`).
- **UI Architecture:** **100% pure Android Views** (do NOT introduce Jetpack Compose or extra third-party dependencies) for deterministic 120Hz frame pacing.
- **Privacy Posture:** **Strict zero-INTERNET offline guarantee** (`android.permission.INTERNET` `tools:node="remove"` must remain untouched; all Dock quick-action chips use installed-app intents or local actions).
- **Build Compatibility:** Keeps verified `compileSdk = 35` / `minSdk = 33` / `targetSdk = 35` while gating Android 16 (API 36), Android 17 (API 37), and Android 18+ features via `PlatformCapabilities` with zero `static final` reflection mutation.
- **Deferred Roadmap:**
  - **Phase 3:** Modular decomposition of large View/Activity classes (`LauncherActivity`, `HomeCockpitView`, `CommandPaletteOverlay`, `SettingsActivity`).
  - **Phase 4:** Next-level launcher features & gestures (Command Palette power tools, drawer-to-home drag, pinned deep-link shortcuts, extra gestures, standard `ActivityOptions` split/freeform launch helpers).

---

## 1. Phase 2 Deliverables

### A. Material 3 Expressive Icon Shapes & Universal Auto-Monochrome Icons
1. **Parametric Expressive Icon Geometry (`apps/ExpressiveIconShapes.kt`)**
   - Added 6 Material 3 Expressive shapes in `IconShape`: `SQUIRCLE`, `CIRCLE`, `COOKIE_4`, `COOKIE_7`, `ARCH`, and `CLOVER`.
   - Cached vector `Path` masks by `(IconShape, sizePx)` via `ConcurrentHashMap` + pure JVM-testable `sampleOutline(...)` + `previewDrawable(...)` for Settings shape pickers and folder previews.
2. **Deterministic Universal Auto-Monochrome Engine (`apps/AutoMonochromeEngine.kt`)**
   - Off-UI-thread, zero-network silhouette extractor operating on raw ARGB pixel arrays (`extractSilhouetteAlpha`, `tintMask`): preserves transparent adaptive foregrounds, isolates solid-background legacy emblems via perceptual color distance, and falls back to dual-polarity luminance splitting on complex gradients.
3. **Style-Aware Two-Lane `IconPipeline` (`apps/IconPipeline.kt`)**
   - Added `IconRenderStyle` and expanded `IconCacheKey` with `shape`, `themedIcons`, `autoMonochrome`, and `effectivePaletteHash` (automatically ignored when `themedIcons == false` to avoid unnecessary cache churn).
   - Renders native Android 13+ `<monochrome>` adaptive layers first, falls back to Universal Auto-Monochrome synthesis when enabled, and masks all full-color & themed icons (plus `FolderIconDrawable` previews in `IconTileView.kt`) cleanly to the active `IconShape`.
   - `updateStyle(...)` automatically evicts stale cache entries on shape/theme/wallpaper-palette changes to respect Android 17 memory budgets.

### B. Android 16–18 Runtime Capability Layer, Wallpaper Depth & Frosted Glass
1. **Centralized `PlatformCapabilities` (`core/PlatformCapabilities.kt`)**
   - **Adaptive Refresh Rate (ARR):** `requestHighRefreshRate(view)` / `clearRefreshRateHint(view)` boost Pixel LTPO to 120Hz during active scrolls, drags, and springs and release back to default at rest.
   - **Rich Pixel Haptics:** Semantic `HapticPreset` (`TAP`, `TICK`, `GESTURE_START`, `GESTURE_END`, `CONFIRM`, `REJECT`, `LONG_PRESS`) mapped to Android 14–17 constants (`SEGMENT_FREQUENT_TICK`, `GESTURE_START/END`, `CONFIRM/REJECT`), routed through `OrbitUi.haptic(view, HapticPreset)`.
   - **Cross-Window Frosted Blur:** `applyWindowBlurBehind(...)` applies hardware blur-behind + dim styling to dialogs and bottom sheets (`OrbitUi.createBottomSheet`, covering Widget Picker, Audio Output, App Picker, and Context menus) when `OrbitUi.blurEnabled` and device cross-window blur are active.
   - **Safe Wallpaper Zoom-Out:** `setWallpaperZoomOutSafe(...)` calls `WallpaperManager.setWallpaperZoomOut` with permanent short-circuiting if restricted/unavailable (zero repeated exception overhead).
2. **Continuous Wallpaper Parallax & Overlay Zoom-Out (`core/WallpaperDepthEngine.kt`)**
   - Pure JVM-testable `WallpaperParallaxMath` (`computeHorizontalOffset`, `computeZoomOut`, `shouldDispatch`) + `WallpaperDepthEngine` driving epsilon-throttled `setWallpaperOffsets` across Home/Feed pages and synchronized zoom-out tied to `BlurEngine.setProgressListener`.
   - Strictly resets zoom-out to `0f` on idle, `onPause`, and `onStop` so Quickstep Recents renders cleanly.
3. **Android 17 Frosted-Glass Surfaces & Large-Screen Readiness (`core/OrbitUi.kt` & Overlays)**
   - Added `OrbitUi.blurEnabled` (synced from `OrbitStore`), `frostedSurfaceFill`, `frostedStrokeColor`, `frostedCard`, and `frostedPanelDrawable`.
   - Applied frosted-glass translucency + 1dp specular hairlines + adaptive large-screen/foldable max-width centering across `SmartspaceView`, `DockView`, `AppDrawerSheet`, `CommandPaletteOverlay`, `FolderOverlay`, `PopupWidgetOverlay`, `MindfulPauseOverlay`, and all `OrbitUi.createBottomSheet` pickers.

### C. Android 17 Home, Dock, Folder Anchor Morph & Continuous Predictive Back
1. **Android 17 Home & Slimmer Dock Personalization (`HomeCockpitView.kt`, `DockView.kt`, `GoogleSearchHelper.kt`)**
   - **Hide Home App Labels:** `OrbitPrefs.showHomeLabels` hides Home grid labels for a clean icon-only layout while keeping labels readable in Folders, Drawer, and Search.
   - **Customizable Dock Search Shortcut Chip:** Slimmed Dock search capsule with tonal `quickActionBtn` supporting `DockSearchAction`: `LENS`, `VOICE`, `SONG_SEARCH`, `TRANSLATE`, `FLASHLIGHT`, and `QUICK_NOTE` (hiding the redundant mic icon when `VOICE` is selected; added `ic_music_note.xml`, `ic_translate.xml`, and offline-safe intent helpers).
2. **Folder Anchor Morph (`FolderOverlay.kt`, `LauncherActivity.kt`)**
   - Captures the tapped folder tile's screen `Rect` and springs the frosted folder card directly out of (and back into) the exact tile coordinates.
3. **Continuous Predictive Back (`LauncherActivity.kt`, `SettingsActivity.kt` & Overlays)**
   - Implemented `handleOnBackStarted`, `handleOnBackProgressed`, `handleOnBackCancelled`, and `handleOnBackPressed` across `FolderOverlay`, `CommandPaletteOverlay`, `AppDrawerSheet`, `PopupWidgetOverlay`, `MindfulPauseOverlay`, Feed/Home pager navigation, and `SettingsActivity` sub-pages—scaling/nudging active surfaces and unwinding blur/zoom continuously with spring recovery on cancel.

### D. Android 16–18 Live Updates Progress Bars in Smartspace
1. **`LiveUpdatesParser` (`core/PlatformCapabilities.kt`) & `OrbitNotificationListener.kt`**
   - Parses Android 16/17 `Notification.ProgressStyle` segments, milestone points, `FLAG_PROMOTED_ONGOING`, `shortCriticalText`, and standard `EXTRA_PROGRESS` / `EXTRA_PROGRESS_INDETERMINATE` fallbacks into `LiveProgressInfo`.
   - Automatically classifies `ProgressStyle` ongoing notifications as Live Activities.
2. **Segmented `LiveProgressBarView` (`smartspace/SmartspaceState.kt`, `smartspace/SmartspaceView.kt`)**
   - Renders multi-segment colored progress tracks, milestone checkpoint dots with contrast halos, standard smooth progress bars, and zero-idle-battery indeterminate dash tracks inside `SmartspaceCard.LiveActivityCard`.

### E. Icons & Appearance Settings Hub (`SettingsActivity.kt`)
- Added dedicated **Icons & Appearance** settings page at the top of the Hub with live in-place controls:
  - 6-shape visual **Material 3 Expressive Icon Shape** picker (`ExpressiveIconShapes.previewDrawable`)
  - **Material You Themed Icons** and **Universal Auto-Monochrome** switches (auto-enabling themed icons if Auto-Monochrome is turned on)
  - **Show Home App Labels** switch
  - 6-option **Dock Search Shortcut Chip** visual selector
  - **Wallpaper Parallax & Depth** and **Frosted Glass & Blur Effects** switches
- All new `OrbitPrefs` fields (`iconShape`, `showHomeLabels`, `dockSearchAction`, `wallpaperParallaxEnabled`) use backward-compatible `@Serializable` defaults so Phase 1 `.orbit.json` backups restore cleanly.

---

## 2. Phase 1 Post-Review Reliability & Performance Tightening

Included in this commit following external code review of Phase 1:

1. **AppCatalog Package-Update Cache Race (`apps/AppCatalog.kt`)**
   - Replaced mutable `ConcurrentHashMap` clear+putAll with an atomically swapped immutable `@Volatile var activityInfoMap` snapshot (eliminating any empty-map window for concurrent `IconPipeline` reads).
   - Coalesced rapid package updates into `pendingInvalidatedPackages` under `refreshLock` and invoked `onPackagesChanged` *after* publishing `activityInfoMap` and *before* emitting `_snapshot.value`.
2. **OrbitTheme Dark-Wallpaper Hint Invalidation (`core/OrbitTheme.kt`)**
   - Updated `invalidateCache(clearWallpaperHint: Boolean = true)` so external/config invalidations clear `cachedDarkTextOnWallpaper = null`, while `WallpaperColors` callbacks pass `clearWallpaperHint = false` to preserve freshly delivered OS color hints with zero extra IPC.
3. **Cold-Start Duplicate Render & Pooled Tile Transform Reset (`HomeCockpitView.kt`, `DockView.kt`, `SpringPhysics.kt`)**
   - Skipped redundant first-layout (`oldh == 0`) grid re-renders in `HomeCockpitView.onSizeChanged` when measured cell height matches `unifiedGrid.cellHeightPx` (while still re-laying out if split-screen/foldable height actually changed).
   - Added `SpringPhysics.resetTransforms(view)` to cancel lingering scale/translation springs and reset `scaleX/Y = 1f`, `translationX/Y = 0f` whenever reusing pooled Home or Dock tiles.
4. **Collision-Free Pager Stable IDs (`LauncherActivity.kt`)**
   - Replaced 32-bit `String.hashCode().toLong()` in `OrbitPagerAdapter.getItemId` with a monotonic `Long` ID map (`HashMap<String, Long>`).

---

## 3. Files Created & Modified

### New Files
- `app/src/main/java/com/orbit/launcher/core/PlatformCapabilities.kt`
- `app/src/main/java/com/orbit/launcher/core/WallpaperDepthEngine.kt`
- `app/src/main/java/com/orbit/launcher/apps/ExpressiveIconShapes.kt`
- `app/src/main/java/com/orbit/launcher/apps/AutoMonochromeEngine.kt`
- `app/src/main/res/drawable/ic_music_note.xml`
- `app/src/main/res/drawable/ic_translate.xml`
- `app/src/test/java/com/orbit/launcher/Phase2ExpressiveTest.kt`
- `docs/PHASE_2_IMPLEMENTATION_PLAN.md`

### Modified Files
- `app/src/main/java/com/orbit/launcher/core/LauncherModels.kt`
- `app/src/main/java/com/orbit/launcher/core/OrbitUi.kt`
- `app/src/main/java/com/orbit/launcher/core/BlurEngine.kt`
- `app/src/main/java/com/orbit/launcher/core/OrbitStore.kt`
- `app/src/main/java/com/orbit/launcher/core/OrbitTheme.kt`
- `app/src/main/java/com/orbit/launcher/core/SpringPhysics.kt`
- `app/src/main/java/com/orbit/launcher/apps/IconPipeline.kt`
- `app/src/main/java/com/orbit/launcher/apps/AppCatalog.kt`
- `app/src/main/java/com/orbit/launcher/search/GoogleSearchHelper.kt`
- `app/src/main/java/com/orbit/launcher/search/CommandPaletteOverlay.kt`
- `app/src/main/java/com/orbit/launcher/workspace/IconTileView.kt`
- `app/src/main/java/com/orbit/launcher/workspace/HomeCockpitView.kt`
- `app/src/main/java/com/orbit/launcher/workspace/DockView.kt`
- `app/src/main/java/com/orbit/launcher/workspace/AppDrawerSheet.kt`
- `app/src/main/java/com/orbit/launcher/workspace/FolderOverlay.kt`
- `app/src/main/java/com/orbit/launcher/workspace/MindfulPauseOverlay.kt`
- `app/src/main/java/com/orbit/launcher/widgets/PopupWidgetOverlay.kt`
- `app/src/main/java/com/orbit/launcher/smartspace/OrbitNotificationListener.kt`
- `app/src/main/java/com/orbit/launcher/smartspace/SmartspaceState.kt`
- `app/src/main/java/com/orbit/launcher/smartspace/SmartspaceView.kt`
- `app/src/main/java/com/orbit/launcher/LauncherActivity.kt`
- `app/src/main/java/com/orbit/launcher/SettingsActivity.kt`

---

## 4. Verification Summary

- **Compilation:** `compile_applet` succeeded cleanly (zero Kotlin/resource errors).
- **Unit Tests (`./gradlew :app:testDebugUnitTest`):** **74/74 tests passing** across 9 test suites, including 10 new Phase 2 tests in `Phase2ExpressiveTest.kt` verifying:
  - All 6 `ExpressiveIconShapes` bounded non-degenerate closed polygon geometry & distinct areas.
  - `AutoMonochromeEngine` transparent foreground, solid background separation, gradient fallback, and ARGB tinting.
  - `IconPipeline.buildCacheKey` isolation across shape, theming, auto-monochrome, and wallpaper `paletteHash`.
  - `LiveUpdatesParser` multi-segment `ProgressStyle`, milestone normalization, `EXTRA_PROGRESS`, indeterminate mode, malformed input resilience, and `ProgressStyle` template detection.
  - `WallpaperParallaxMath` continuous offsets, zoom-out clamping, and epsilon/endpoint dispatch rules.
  - Phase 1 → Phase 2 `.orbit.json` backup backward compatibility and round-trip serialization.
