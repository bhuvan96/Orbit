# Orbit Launcher — Architecture Guide

Orbit Launcher is built as a pure Android Views application (`View`, `ViewGroup`, `ViewPager2`, `RecyclerView`) with `kotlinx.serialization`, Material You dynamic color tokens (`OrbitPalette`), and zero third-party UI, billing, or telemetry overhead.

---

## 1. Single-Edition Sideload Architecture

Orbit ships as a single free, sideload-only APK with every capability included and zero monetization, paywalls, or Play Store flavor splits. All high-privilege integrations (Accessibility global actions, Screenshot Watcher/Radar, and Keep-Active overlay) remain strictly opt-in behind explicit disclosures and zero background polling.

---

## 2. Package Map (`com.orbit.launcher`)

| Package | Responsibility |
| :--- | :--- |
| `apps` | Installed app catalog, multi-profile resolution, adaptive/monochrome icon pipeline (`IconPipeline`, `AutoMonochromeEngine`) |
| `core` | Immutable models (`OrbitPrefs`, `OrbitLayout`, `InstantPlaceCard`), `OrbitStore` persistence, backup/restore (`OrbitBackupManager`), `SpatialReflowEngine`, `OnlineFeaturesEngine` |
| `edge` | Floating `SYSTEM_ALERT_WINDOW` Edge Flick handle & panel (`EdgeFlickController`, `EdgePanelOverlay`, `EdgePlaceAndQrController`), Floating Pin Cards, Multi-Paste Queue, Clipboard Intents, offline QR |
| `keepactive` | Pocket-safe Keep-Active presence service & sheet |
| `mindful` | Mindful Pause timers, usage-access foreground checks, time-up overlay (`MindfulTimerManager`) |
| `screenshot` | Zero-polling ContentObserver & gallery Screenshot Radar (`ScreenshotWatcher`, `ScreenshotRadarSource`) |
| `search` | Raycast-style `CommandPaletteOverlay`, offline `ExpressionEngine`, slash/quick-capture commands, `ClipboardVault`, snippets |
| `settings` | Declarative `SettingsRegistry`, tokenized `SettingsSearchEngine`, `SettingsPresetsEngine`, `SettingsPlaceAndLocationSheets` |
| `smartspace` | Lifecycle-gated `SmartspaceEngine`, calendar/media/audio/BT/alarm/OTP/parked-car/departure/place-card sources, `SmartspaceActionSheetCoordinator` |
| `ui` | Shared M3 design system (tokens, surfaces, controls, sheets, feedback) |
| `widgets` | `OrbitWidgetHost`, `WidgetStackView`, `SmartWidgetStackEngine`, resize/stack coordinators, `WidgetPickerOverlay` |
| `workspace` | Paged `HomeCockpitView`, `HomeCellGrid`, `DockView`, `LargeFolderTileView`, `FeedPaneView`, `FeedNoteEditorSheet`, `AnchoredQuickPopup`, drag/action coordinators |

Top-level wiring: `OrbitApp` initializes `AppGraph` (lazy dependency graph), `LauncherActivity` hosts the Home cockpit pager, and `SettingsActivity` renders the searchable Settings Hub.

---

## 3. Unidirectional State & Lifecycle Gating

- **Single Source of Truth**: `OrbitStore` exposes Kotlin `StateFlow` streams (`prefs`, `layout`, `notes`, `snippets`, `placeCards`, `weatherCache`, `parkedCar`, `focusTimer`).
- **Passive Observation**:
  - `SmartspaceEngine` combines active streams using `SharingStarted.WhileSubscribed(1000L)`, plus a boundary scheduler that schedules a wakeup **only** for the exact next state expiry (timer end, meeting window, parked-car age, pickup TTL).
  - Passive location is read only on-demand while interactive (Home resume or Edge Flick open)—never via `ACCESS_BACKGROUND_LOCATION` or continuous location requests.
- **Activity Modularity**: `LauncherActivity` and `SettingsActivity` delegate contextual sheets and secondary workflows to focused coordinators.

---

## 4. Serialization & Backup Stability (`.orbit.json`)

- `OrbitBackupManager` encodes preferences, home pages, dock items, public notes (up to `OrbitStore.MAX_NOTE_TEXT_CHARS = 4_000`), snippets, and place cards with `ignoreUnknownKeys = true` and `encodeDefaults = true`.
- Device-specific `AppWidgetId` bindings are excluded or re-mapped safely on restore.
- All `OrbitPrefs` fields **must preserve existing property names / `@SerialName` keys and supply defaults** so historical backups always decode cleanly without migrations failing (`ArchitectureGuardrailTest` enforces this on every build).
