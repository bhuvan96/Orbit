# Phase 6 Implementation Plan — Precision Edit Carousel, Tactile Drag Mechanics, Visual Polish & Auto Empty-Page Pruning

## Executive Audit & Resolved Pain Points

Before Phase 6, long-pressing the Home screen or icons exposed five tactile and visual friction points:
1. **Confusing Edit Mode screen layout & Back-gesture collisions**: Full-bleed pages made swiping to adjacent screens fight Android's edge Back gesture, with no visual cue of neighboring pages.
2. **Accidental icon drags & unintended folder creation**: Moving a finger while trying to swipe screens in Edit Mode accidentally lifted icons, and dragging near another icon triggered folder grouping too easily.
3. **Sluggish landing indicator**: The plain squircle drop indicator trailed far behind fast finger movement, making drop landing spots feel laggy and unpredictable.
4. **Delayed Home popup dim & App Drawer close flash**: Long-pressing a Home icon only dimmed the background *after* lifting the finger, and closing the App Drawer briefly snapped blur/dim back to `1f` mid-close, creating a visible screen flash.
5. **Lingering empty Home screens**: Removing the last app or widget from a page left blank orphan screens behind until manually deleted.

Phase 6 solves all five pain points with deterministic geometry, instant-snap visual feedback, and clean lifecycle math.

---

## Architecture & Delivered Components

### 1. Zoomed-Out Edit Mode Carousel & Back-Gesture Protection (`LauncherActivity.kt`, `HomeCockpitView.kt`, `EditAddPageCardView.kt`, `EditCarouselSlotMath`)
- **Peeking Neighbor Carousel**: Entering Edit Mode switches `ViewPager2` into a zoomed-out framed-card carousel (`clipToPadding = false`, `11%` horizontal peek padding, `0.92×` neighbor scale & subtle alpha falloff) so users see and tap adjacent Home screens directly.
- **Trailing `+ Add Screen` Card (`EditAddPageCardView.kt`)**: Automatically appended after the last Home screen during Edit Mode when under `OrbitLayout.MAX_HOME_PAGES`, with `EditCarouselSlotMath` managing slot offsets cleanly whether Feed is enabled or disabled.
- **Per-Card Edit Header & Actions**: Each screen card displays its screen label (`Main` / `Screen N`), `Set Main`, and safe `Delete` controls, plus edge gesture exclusion rects along both sides during Edit Mode and active drags so horizontal paging never collides with Android's system Back gesture.

### 2. Hold-to-Lift vs. Immediate Swipe Paging (`HomeDragMath.kt`, `HomeCockpitView.kt`)
- **Clear Gesture Separation**: `HomeDragMath.classifyEditSwipeVsHold` distinguishes an immediate horizontal swipe (`PAGING_SWIPE`, cleanly handed off to `ViewPager2`) from a deliberate `160ms` stationary hold (`EDIT_HOLD_LIFT_MS`) to lift an icon or widget for dragging.
- **Predictable Reflow**: Reduced displacement dwell (`DISPLACE_DWELL_MS = 65ms`), faster settle (`IDLE_SETTLE_MS = 55ms`), and velocity deferral (`DEFAULT_SPEED_DEFER_DP_PER_SEC = 720dp/s`) keep icons from scattering while crossing the grid quickly.

### 3. Tightened Folder Grouping & Visible Hold-to-Group Ring (`HomeDragMath.kt`, `ExternalDragPreviewController.kt`, `WorkspaceDragController.kt`)
- **Tighter Center Core + Hysteresis**: Narrowed merge core to `±22%` enter (`MERGE_CORE_ENTER_FACTOR = 0.22f`) and `±27%` exit (`MERGE_CORE_EXIT_FACTOR = 0.27f`), routing outer tile touches safely to displacement instead of accidental grouping.
- **Visible `220ms` Hold-to-Group Progress Ring**: Hovering inside the center core draws a crisp animated progress arc (`MERGE_HOLD_RING_MS = 220ms`) and snaps into folder-creation highlight only once the ring completes.

### 4. Instant-Snap Translucent Silhouette Landing Indicator (`HomeCockpitView.kt`, `ExternalDragPreviewController.kt`)
- Replaced the slow trailing squircle animation with an **instant-snap translucent silhouette + crisp primary ring** that locks onto the active target cell immediately on entry, giving 1:1 visual certainty of where the dragged app or folder will land.

### 5. Immediate Long-Press Dim & Zero-Flash App Drawer Close (`AnchoredQuickPopup.kt`, `AppDrawerSheet.kt`, `HomeDragMath.kt`)
- **Immediate Dim on Popup Appear**: `AnchoredQuickPopup` fades in its backdrop dim scrim immediately when the popup arms during a long-press (instead of waiting for finger release), while still remaining touch-transparent so sliding away seamlessly transitions into a drag.
- **Monotonic Drawer Close Blur**: `HomeDragMath.resolveOverlayBlurProgress` and `AppDrawerSheet.close()` drive workspace blur, window dim, and wallpaper zoom monotonically from `bgView.alpha` down to `0f` without snapping back to `1f` or tearing off in a single frame.

### 6. Automatic Empty Home Screen Pruning (`OrbitLayoutEngine.kt`, `OrbitStore.kt`, `LauncherActivity.kt`)
- **`HomePage.isEmpty` & `OrbitLayout.pruneEmptyPages`**: Automatically removes any Home screen with zero apps, shortcuts, folders, and widgets while always retaining at least one screen and reassigning `primaryPageId` if the primary screen becomes empty.
- **Temporary Protected Empty Pages**: `OrbitStore.protectEmptyPage(...)` preserves newly created screens during active drags, Tap-to-Move, and Edit Mode (`+ Add Screen`), then automatically prunes any screen left empty when the gesture finishes or Edit Mode exits.

---

## Privacy, Performance & Verification
- **Zero new Gradle dependencies** and **zero new Android permissions**.
- **JVM Unit Tests**:
  - `Phase6PrecisionEditDragTest.kt` verifies Phase 6 timing/geometry constants, swipe-vs-hold classification, tightened merge core & hysteresis, monotonic overlay blur resolution, and `EditCarouselSlotMath`.
  - `EmptyPagePruningTest.kt` verifies `HomePage.isEmpty`, automatic pruning while preserving widgets/order/at-least-one screen, temporary protected page IDs, and `OrbitStore` pruning on mutation & protection release.
