# Orbit Launcher — Phase 3: Modular Architecture & Maintainability Refactor

> **Status:** Completed  
> **Summary:** Decomposes Orbit Launcher's five largest monolithic modules into clean, focused, single-responsibility pure-View components and testable coordinators—achieving strict zero-behavior-change parity while cutting cognitive complexity, preventing regressions, and laying a rock-solid foundation for Phase 4 features.

---

## Scope & Core Guarantees

- **Scope:** Full modularization across all five large units (`LauncherModels.kt`, `CommandPaletteOverlay.kt`, `SettingsActivity.kt`, `HomeCockpitView.kt`, and `LauncherActivity.kt`).
- **Behavior Guarantee:** **Strict behavior-preserving refactor only**—zero UX, layout, animation, gesture, or serialization changes. All existing `.orbit.json` backups, DataStore preferences, 120Hz springs, frosted-glass styles, and Phase 1–2 polish behave identically.
- **Test Strategy:** Expanded JVM unit test suite (`Phase3ArchitectureTest.kt`) covering newly extracted coordinators and pure-math helpers alongside all 74 existing unit tests.
- **Preserved Core Invariants:** 100% pure Android Views (no Jetpack Compose, no new third-party dependencies) and strict zero-`INTERNET` offline privacy remain untouched.

---

## 1. Overview & Core Concept

### Why Phase 3 Matters
After Phase 1's 120Hz reliability hardening and Phase 2's Android 17 flagship polish, Orbit Launcher's feature set is rich—but five core files had grown between ~1,040 and ~2,380 lines each. Mixing UI layout, touch state machines, widget host lifecycle, undo stacks, and serialization algorithms inside massive classes slows down iteration and increases the chance of accidental side effects when building Phase 4 features.

### Key Value Delivered
- **Clean Separation of Concerns:** Activities and top-level Views become thin orchestrators; touch state machines, adapters, bottom bars, widget binding flows, and layout algorithms live in dedicated collaborators.
- **Direct JVM Testability:** Pure state and math logic previously buried inside Android `Activity` and `View` classes (overlay back-navigation priority, Edit Mode undo history, widget span/resize clamping, bounded UTF-8 reading, permission counting, and primary Go-result selection) is directly unit-testable on the JVM without an emulator.
- **Faster Phase 4 Velocity:** Adding new gestures, drawer-to-home drag, or Command Palette power tools in Phase 4 touches small, obvious modules instead of navigating 2,000-line files.

---

## 2. Zero-Change Visual & Behavioral Guarantee

Every visible pixel, gesture threshold, animation curve, and settings flow remains identical:

- **Home & Multi-Page Workspace:** Same pooled icon tiles, Material 3 Expressive icon shapes (`n = 3.3` soft squircle default), Universal Auto-Monochrome icons, wallpaper parallax across Home + Feed, Edit Mode drag/merge/undo, and interactive widget placement/4-edge resizing.
- **Overlays & Predictive Back:** Same anchor-morphed Folders, frosted-glass surfaces, cross-window sheet blur, ARR frame-rate hints, and continuous edge-swipe Predictive Back priority order (**Mindful Pause → Command Palette → Pop-up Widget → Folder → App Drawer → Feed/Secondary Page → Home**).
- **Command Palette & Settings Hub:** Same 0ms synchronous app/notification/expression search, debounced parallel providers, clips strip, and 8-category Material 3 Expressive Settings hub with live in-place controls.
- **Data & Backup Compatibility:** Every `@Serializable` model class name, package, and JSON field name stays unchanged so existing DataStore state and `.orbit.json` backups load seamlessly.

---

## 3. Key Architectural Decisions

- **Composition & Delegation Over Inheritance or Heavy DI:** Extracted focused collaborator classes injected via simple constructors, preserving zero-overhead startup and avoiding Hilt/Dagger bloat.
- **Preserved Package Names & Serialization Contracts:** Split large layout mutation logic out of `LauncherModels.kt` into `HomePageEngine` and `OrbitLayoutEngine` within `com.orbit.launcher.core` while preserving every public data-class signature and `@Serializable` schema.
- **Pure Logic Extracted From Views:** Isolated `EditModeUndoStack`, `BackTargetResolver`, `WidgetResizeMath`, `WidgetSpanMath`, `SettingsSystemHelper`, and `CommandPaletteExecutor.selectPrimaryGoResult` so they run directly under JVM unit tests.

---

## 4. Modular System Architecture

```text
┌───────────────────────────────────────────────────────────────────────────────────┐
│                         LAUNCHER ORCHESTRATION SHELL                              │
│  ┌─────────────────────────────────────────────────────────────────────────────┐  │
│  │ LauncherActivity (Lifecycle, Insets, State Observation, Overlay Wiring)     │  │
│  └──┬───────────────────┬───────────────────┬──────────────────┬───────────────┘  │
│     │                   │                   │                  │                  │
│     ▼                   ▼                   ▼                  ▼                  │
│  ┌─────────────────┐ ┌─────────────────┐ ┌────────────────┐ ┌──────────────────┐  │
│  │ OrbitPager      │ │ LauncherWidget  │ │ EditModeUndo & │ │ BackNavigation & │  │
│  │ Adapter         │ │ Coordinator     │ │ EditBottomBar  │ │ WorkspaceActions │  │
│  │ • DiffUtil      │ │ • Bind/Config   │ │ • Bounded Undo │ │ • Priority Back  │  │
│  │ • Monotonic IDs │ │ • Span Math     │ │ • Palette Bar  │ │ • Sheets/Launches│  │
│  └────────┬────────┘ └────────┬────────┘ └────────┬───────┘ └────────┬─────────┘  │
└───────────┼───────────────────┼───────────────────┼──────────────────┼────────────┘
            │                   │                   │                  │
            ▼                   ▼                   ▼                  ▼
┌───────────────────────────────────────────────────────────────────────────────────┐
│                       WORKSPACE, SEARCH & SETTINGS MODULES                        │
│                                                                                   │
│  ┌───────────────────────────────┐      ┌──────────────────────────────────────┐  │
│  │ HomeCockpitView (Page Shell)  │      │ CommandPaletteOverlay (Search Shell) │  │
│  │  ├─► HomeCellGrid             │      │  ├─► CommandPaletteAdapter           │  │
│  │  ├─► WidgetPlacementOverlay   │      │  │   (ListAdapter + ViewHolders)     │  │
│  │  │   └─► WidgetResizeMath     │      │  └─► CommandPaletteExecutor          │  │
│  │  └─► ExternalDragPreviewCtrl  │      │      (Action & Intent Dispatcher)    │  │
│  └──────────────┬────────────────┘      └──────────────────┬───────────────────┘  │
│                 │                                          │                      │
│  ┌──────────────▼──────────────────────────────────────────▼───────────────────┐  │
│  │ SettingsActivity (Navigation Hub & Predictive Back)                         │  │
│  │  ├─► SettingsComponents (Segmented Cards, Shape/Grid/Focus/Chip Pickers)    │  │
│  │  └─► SettingsSystemHelper (Bounded Backup IO, Role & Permission Summary)    │  │
│  └──────────────┬──────────────────────────────────────────────────────────────┘  │
└─────────────────┼─────────────────────────────────────────────────────────────────┘
                  │
                  ▼
┌───────────────────────────────────────────────────────────────────────────────────┐
│                    SERIALIZABLE CORE MODELS & LAYOUT ENGINES                      │
│  ┌─────────────────────────┐  ┌────────────────────────┐  ┌────────────────────┐  │
│  │ LauncherModels.kt &     │  │ HomePageEngine.kt      │  │ OrbitLayoutEngine  │  │
│  │ OrbitPrefs              │  │ • Slot Resolution      │  │ • Overflow Rebal.  │  │
│  │ (@Serializable Schema)  │  │ • Collision Shifting   │  │ • Cross-Page Moves │  │
│  │ (100% Unchanged JSON)   │  │ • Widget Placement     │  │ • Dock/Folder Ops  │  │
│  └─────────────────────────┘  └────────────────────────┘  └────────────────────┘  │
└───────────────────────────────────────────────────────────────────────────────────┘
```

### Extracted Modules

1. **Core Models & Layout Engines (`com.orbit.launcher.core`)**
   - `HomePageEngine.kt` — single-page slot packing, collision shifting, folder ungrouping/dissolving, widget occupancy & placement scoring.
   - `OrbitLayoutEngine.kt` — multi-page overflow rebalancing, cross-page moves/grouping, Dock transfers, and folder-to-home/dock extraction.
   - `LauncherModels.kt` — slim `@Serializable` schema with 1-line delegations preserving 100% API and JSON compatibility.
2. **Command Palette (`com.orbit.launcher.search`)**
   - `CommandPaletteAdapter.kt` — `DiffUtil`-backed `ListAdapter` and reusable `PaletteVH`.
   - `CommandPaletteExecutor.kt` — action/intent dispatcher for all `SearchResult` subtypes, expanded notifications, clipboard clips, and `selectPrimaryGoResult`.
   - `CommandPaletteOverlay.kt` — slim overlay shell, animations, strips, and predictive back.
3. **Settings Hub (`com.orbit.launcher`)**
   - `SettingsComponents.kt` — reusable Material 3 Expressive segmented card builders (Focus Mode, Hub rows, Grid Size, Icon Shape, Dock Search Chip, Switches, Action rows).
   - `SettingsSystemHelper.kt` — bounded UTF-8 stream reader, permission counter, Default Home role checks, and label/icon mappers.
   - `SettingsActivity.kt` — slim page router, lifecycle, and predictive back handler.
4. **Home Cockpit (`com.orbit.launcher.workspace`)**
   - `HomeCellGrid.kt` — unified fixed-cell grid canvas and widget/cell rect math.
   - `WidgetPlacementOverlay.kt` — interactive placement overlay, 4-edge resize handles, and pure `WidgetResizeMath`.
   - `ExternalDragPreviewController.kt` — drop highlight, delayed neighbor displacement preview, and folder-merge arming controller.
   - `HomeCockpitView.kt` — slim page shell composing grid, widgets, pooled tiles, edit bar, and touch dispatch.
5. **Launcher Activity (`com.orbit.launcher`, `widgets`, `workspace`)**
   - `OrbitPagerAdapter.kt` — `DiffUtil` `ViewPager2` adapter with collision-free monotonic `Long` stable IDs.
   - `EditModeController.kt` — pure `EditModeUndoStack` and themed `EditModeBottomBar`.
   - `BackNavigationCoordinator.kt` — pure `BackTargetResolver` and `OnBackPressedCallback` coordinator.
   - `LauncherWidgetCoordinator.kt` — pure `WidgetSpanMath`, widget pick/bind/configure/commit flow, and widget context sheet.
   - `WorkspaceActionsCoordinator.kt` — app/folder context menus, add-apps/create-folder/add-to-folder sheets, folder ungrouping, swipe-down shortcuts, shade expansion, and audio output switching.
   - `LauncherActivity.kt` — thin lifecycle, insets, state observation, and coordinator orchestrator.

---

## 5. Verification

- Added `app/src/test/java/com/orbit/launcher/Phase3ArchitectureTest.kt` covering `EditModeUndoStack`, `BackTargetResolver`, `WidgetResizeMath`, `WidgetSpanMath`, `SettingsSystemHelper`, `CommandPaletteExecutor.selectPrimaryGoResult`, and delegated `HomePageEngine` / `OrbitLayoutEngine` parity.
- Verified clean build (`compile_applet`) and full JVM unit test suite (`./gradlew :app:testDebugUnitTest`) with 0 failures.
