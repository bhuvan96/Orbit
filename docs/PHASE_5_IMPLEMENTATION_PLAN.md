# Phase 5 Implementation Plan — Spatial Editing, Tactile Drag-and-Drop & Flagship Widget Studio

## Executive Audit & Flagship Benchmarks

Before Phase 5, Orbit's editing experience had several high-impact friction points compared to modern flagship launchers:
1. **Slow, modal long-press menus (`420ms`–`480ms`)** forced users to choose between waiting for a bottom sheet or fighting touch-slop to drag.
2. **Edit Mode hid the bottom Dock**, preventing direct Home-to-Dock drops while rearranging, and lacked Redo, Multi-Select Batch editing, and a Page Manager.
3. **Widgets couldn't be dragged directly** after long-pressing, couldn't be stacked by dragging one onto another, couldn't be dragged out of the Widget Picker, and showed a blank placeholder box during new-widget placement.
4. **No live app auto-parting** around moving/resizing widgets, and folders were restricted to `1×1` cells without ColorOS-style direct-launch `2×2` expansion.

Phase 5 synthesizes the strongest ergonomics from four flagship platforms into Orbit's pure Android Views + 120Hz `SpringPhysics` architecture:
- **iOS 27**: Tactile icon-anchored popups with drag-away anytime, inline App-to-Widget creation, velocity-tilted drag ghosts, and drag-widget-onto-widget Smart Stack creation.
- **Android 17 (Pixel Launcher)**: Precision **Tap-to-Move** open-cell placement with bottom Page Jump Pill Strip, collapsible dynamic app shortcuts, and floating Top Remove / App Info / Uninstall drop pills.
- **Samsung One UI 9.5**: **Zoomed-out (`0.88×`) Edit Mode**, full **Page Manager** carousel (reorder, Set Main, delete, add), and **Multi-Select Batch** move / folder grouping / removal.
- **ColorOS 17**: **`2×2` Direct-Launch Large Folders** (3 direct-launch apps + 2×2 mini-mosaic expander) and live app auto-parting around moving/resizing widgets.

---

## Architecture & Delivered Components

### 1. Spatial Reflow, Models & History Engines (`core/` + `EditModeController.kt`)
- **`SpatialReflowEngine.kt`**: Pure JVM-testable geometry engine handling `2×2` folder footprints, clamping, live app parting shifts (`computePartingPreviewShifts`), widget-onto-widget overlap stacking (`STACK_OVERLAP_THRESHOLD = 0.55f`), and collision-free `2×2` anchor solving (`findBestLargeFolderAnchor`).
- **`LauncherModels.kt` & `OrbitLayoutEngine.kt`**:
  - Added `spanCols` / `spanRows` (`isLargeFolder`) to `WorkspaceItem.Folder`.
  - Added `primaryPageId` & `primaryPageIndex()` to `OrbitLayout` so any Home screen can be set as the Main Smartspace screen.
  - Added `reorderHomePages`, `setPrimaryHomePage`, `moveWidgetBetweenPages`, `stackWidgets`, `toggleFolderLargeMode`, `batchMoveItemsToPage`, `batchGroupItemsIntoFolder`, and `batchRemoveItems`.
- **`HomePageEngine.kt`**: Updated `resolveSlots` so `2×2` large folders reserve their full 4-cell footprint without overlapping `1×1` icons or widgets.
- **`HomeDragMath.kt`**: Added `computeVelocityTiltDeg` for subtle horizontal drag inertia (`±4.2°` icons, `±2.2°` widgets).
- **`EditModeUndoStack`**: Upgraded to a 20-step bidirectional Undo + Redo stack.
- **`EditModeBottomBar`**: Added `Pages` button, morphing Multi-Select Batch bar (`Folder`, `Move`, `Remove (N)`, `Clear`), and smart chrome syncing that keeps the live Dock visible whenever a single-item drag allows Dock drops.

### 2. Icon-Anchored Quick Popups & Drag-Away Touch Flow
- **`AnchoredQuickPopup.kt`**: Frosted M3 floating popup anchored above/below the pressed item (`300ms` icons, `340ms` widgets). Opens in pass-through mode while the finger remains held so sliding past `touchSlop` dissolves the popup immediately into a drag; lifting promotes the popup to interactive scrim mode.
  - **App popup**: `Move` (Tap-to-Move), `Edit` (full AppActionMenu), `Info`, `Remove`, `Uninstall` + async **Inline App-to-Widget strip** + **Collapsible Dynamic Shortcuts** with 1-tap `Pin`.
  - **Folder popup**: `Move`, `2×2`/`1×1` toggle, `Add`, `Ungroup`, `Remove`, and `Cover Mode` toggle.
  - **Shortcut popup**: `Move`, `Rename`, `Dock`/`Unpin`, `Remove`.
  - **Widget popup**: `Resize`, `Stack +`, `Setup` (if configurable), `Remove`.

### 3. Floating Top Drop Pills, Live Widget Drag & Auto-Stacking
- **`TopDragDropZoneBar.kt`**: Contextual floating top bar (`Remove`, `App Info`, `Uninstall`) with `48dp` targets, spring hover scaling, and error-container highlighting.
- **`WorkspaceDragController.kt` & `ExternalDragPreviewController.kt`**:
  - Unified `DragOrigin` across `HOME_PAGE`, `DOCK`, `FOLDER`, `DRAWER`, `BATCH`, `WIDGET`, and `NEW_WIDGET`.
  - Live widget drag preview with real-time app auto-parting and widget-onto-widget Smart Stack highlight (`>= 55%` overlap).
  - Reduced displacement dwell to `130ms`, added real app names in folder merge hints, and wired velocity-based drag ghost rotation.

### 4. Spatial Edit Mode, Tap-to-Move, Page Manager & `2×2` Large Folders
- **`HomeCockpitView.kt`**: `0.88×` spring zoom in Edit Mode, `Pages` / `Undo` / `Redo` / `Done` header, Multi-Select tap toggling in Edit Mode with stacked batch drag ghost, and native `2×2` `LargeFolderTileView` rendering.
- **`LargeFolderTileView.kt`**: ColorOS-style `2×2` frosted folder card with 3 direct-launch app tiles and a 4th slot that launches directly (when 4 apps) or renders a tappable 2×2 mini-mosaic expander (when 5+ apps), plus long-press popup & drag-away.
- **`TapToMoveOverlay.kt`**: Glowing dashed open-cell targets directly over the Home grid + bottom Page Jump Pill Strip (`Screen 1..N`, `+ New Screen`, `Pin to Dock`).
- **`PageManagerOverlay.kt`**: Zoomed-out Home screen carousel with miniature spatial previews, `Set Main`, `◀`/`▶` page reordering, safe page deletion (reclaiming AppWidgetIds), and `+ Add Screen`.

### 5. Flagship Widget Studio & Visual App Picker
- **`WidgetCategoryClassifier.kt`**: Offline category classifier (`All`, `Featured`, `Time & Weather`, `Productivity`, `Media`, `Essentials`) + featured preview scorer.
- **`WidgetPickerSheet.kt`**: Category filter chips, horizontal Featured live-preview carousel, aspect-ratio-aware previews, and `260ms` long-press drag-out directly onto the Home screen.
- **`WidgetPlacementOverlay.kt`**: Upgraded to `48dp × 48dp` pill handles on all 4 edges + bottom-right 2D corner handle (`WidgetResizeMath.applyCornerResize`), live preview bitmap rendering for newly added widgets, and live app auto-parting while moving/resizing.
- **`AppPickerSheet.kt`**: Added a 4-column visual icon grid mode for multi-select Home & folder app pickers with check badges and placement status tags.

---

## Privacy, Performance & Verification
- **Zero new Gradle dependencies** and **zero new Android permissions** (offline-first, zero `INTERNET`).
- **100% pure Android Views + 120Hz `SpringPhysics`** with `48dp` minimum touch targets on all new handles, drop pills, and edit actions.
- **JVM Unit Tests**: `Phase5SpatialEditingTest.kt` covers `SpatialReflowEngine`, `HomePageEngine` `2×2` footprints, `OrbitLayoutEngine` Phase 5 mutations, `EditModeUndoStack` Undo/Redo, `WidgetResizeMath.applyCornerResize`, `HomeDragMath.computeVelocityTiltDeg`, and `WidgetCategoryClassifier`.
