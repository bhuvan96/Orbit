# Phase 4 Implementation Plan: Power Features & Gestures

## Goals
Elevate Orbit Launcher from a rock-solid, modular daily-driver into a keyboard-fast, gesture-native Pixel power launcher—while strictly preserving Orbit's core guarantees:
- **Zero `android.permission.INTERNET`**, zero location permissions, zero new third-party dependencies.
- **100% pure Android Views + 120Hz `SpringAnimation`** physics.
- **Strict backward compatibility** for existing DataStore preferences, layouts, and `.orbit.json` backups.

---

## 1. Continuous Drawer-to-Home & Dock Drag-and-Drop
- **Layout Engine (`OrbitLayoutEngine.kt`, `LauncherModels.kt`):**
  - Added `insertNewAppAtHomeSlot`, `groupNewAppWithHomeItem`, and `insertNewAppToDock` with deduplication, widget-cell collision avoidance, and overflow rebalancing.
- **Drag Controller (`WorkspaceDragController.kt`, `AppDrawerSheet.kt`):**
  - Added `DragOrigin.DRAWER` and `beginDrawerDrag(...)` so long-pressing and dragging an app inside `AppDrawerSheet` immediately lifts a live floating proxy, collapses the drawer via `closeForDrag()`, and hands the active pointer stream straight into `DragRootFrameLayout` for continuous Home grid placement, folder merging, edge screen-flipping, or Dock insertion.

## 2. Pinned Deep-Link Shortcuts on Home & Dock
- **Model & Serialization (`LauncherModels.kt`, `OrbitLayoutEngine.kt`):**
  - Added `@Serializable @SerialName("shortcut") WorkspaceItem.Shortcut` storing `packageName`, `shortcutId`, `label`, `userSerial`, and `slot`, fully supported in `.orbit.json` backup/restore and across Home ↔ Dock drag-and-drop.
  - Added `pinShortcutToHome` and `pinShortcutToDock` with duplicate suppression and overflow rebalancing.
- **Shaped Icon + Parent Badge Pipeline (`IconPipeline.kt`, `IconTileView.kt`):**
  - Added `IconPipeline.bindShortcut(...)` loading `LauncherApps.getShortcutIconDrawable` asynchronously off the main thread, applying the active Material 3 Expressive icon shape mask, and compositing a crisp bottom-right circular parent-app badge.
- **Pinning Entry Points & Management (`PinRequestActivity.kt`, `AppActionMenu.kt`, `CommandPaletteAdapter.kt`, `WorkspaceActionsCoordinator.kt`, `AppLauncher.kt`):**
  - Upgraded OS `PinRequestActivity` (`REQUEST_TYPE_SHORTCUT`) to persist real `WorkspaceItem.Shortcut` entries.
  - Added inline `"Pin"` action chips on dynamic shortcuts in both `AppActionMenu` and `CommandPaletteOverlay`.
  - Added `showShortcutMenu` (Open, Rename, Pin/Remove Dock, Move Screen, Rearrange, Remove) and `AppLauncher.launchPinnedShortcut` / `pinDynamicShortcut`.

## 3. Offline Command Palette Power Tools
- **Slash Commands (`SlashCommandRegistry.kt`, `CommandPaletteEngine.kt`, `CommandPaletteExecutor.kt`):**
  - Added instant `/` command mode (`sectionRank = 0`, zero web-search noise) supporting `/focus [all|work|personal|evening]`, `/edit`, `/page <n>`, `/feed`, `/drawer`, `/settings`, `/backup`, `/torch`, `/lock`, `/shade`, `/qs`, `/recents`, `/screenshot`, and `/audio`.
- **Upgraded Dynamic Shortcut Search (`AsyncProviders.kt`, `CommandPaletteAdapter.kt`):**
  - Added pure testable `ShortcutRanker` scoring shortcut labels, app labels, and multi-token `"app shortcut"` queries across unlocked user profiles, rendered with real shortcut icons and 1-tap Pin.
- **Offline Timezone, Percentage/Tip & Date/Epoch Math (`ExpressionEngine.kt`):**
  - Cross-timezone conversion (`"3pm est to ist"`, `"14:30 utc in pst"`, `"now in tokyo"`).
  - Percentage & tip math (`"15% of 240"`, `"250 + 18%"`, `"120 - 25%"`, `"45 is what % of 180"`, `"tip 18% on 84.50"`).
  - Date & epoch math (`"today + 45 days"`, `"days until dec 25"`, `"days between 2026-03-01 and 2026-06-15"`, `"week number"`, `"unix"`).

## 4. Extra Configurable Home Gestures & Settings Action Picker
- **Gesture Model & Migration (`LauncherModels.kt`, `HomeGestureResolver.kt`):**
  - Unified 6 Home gestures (`SWIPE_UP`, `SWIPE_DOWN`, `DOUBLE_TAP`, `TWO_FINGER_DOWN`, `TWO_FINGER_UP`, `PINCH_IN`) mapped to 16 `HomeGestureAction` options (including `OPEN_APP` with per-gesture app targets), migrating legacy `swipeDownAction` and `doubleTapLock` automatically.
- **Multi-Touch Detection & Execution (`HomeCockpitView.kt`, `HomeGestureDispatcher.kt`, `OrbitAccessibilityService.kt`):**
  - Added two-finger vertical swipe and pinch-in detection cleanly isolated from single-finger drag, ViewPager2 paging, and widget touches.
  - Extended optional `OrbitAccessibilityService` with `expandQuickSettings()`, `openRecents()`, and `takeScreenshot()`.
- **Settings Gesture Action Picker (`SettingsActivity.kt`, `AppPickerSheet.kt`):**
  - Upgraded **Settings › Gestures & Shortcuts** with all 6 gestures, a Material 3 Expressive 16-action bottom-sheet picker, single-tap `AppPickerSheet` for `OPEN_APP`, **Reset Gestures to Defaults**, and `EXTRA_INITIAL_PAGE` deep-linking (used by `/backup`).

## Verification
- Added `Phase4PowerFeaturesTest.kt` covering offline math/dates/timezones, slash commands, shortcut ranking, gesture resolution/migration, Drawer-to-Home drop/merge/dock invariants, and `WorkspaceItem.Shortcut` backup round-trips.
- Verified zero-warning compilation and full JVM unit test suite pass via `./gradlew testDebugUnitTest assembleDebug`.
