package com.orbit.launcher.workspace

import com.orbit.launcher.ui.dp
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserManager
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Icon-anchored Material 3 Expressive Quick Action popup inspired by iOS, Android 17 Pixel Launcher,
 * Samsung One UI, and ColorOS.
 *
 * Lifecycle:
 * 1. Shown immediately on 300ms long-press in non-intercepting mode so the user can still
 *    slide their finger past touchSlop to seamlessly dissolve the popup and begin dragging.
 * 2. When the finger lifts without dragging, [promoteToInteractive] enables tap-outside scrim dismissal.
 * 3. Includes Android 17 collapsible dynamic shortcuts + iOS/ColorOS inline App-to-Widget chips.
 */
class AnchoredQuickPopup(context: Context) : FrameLayout(context) {

    data class QuickAction(
        val iconRes: Int,
        val label: String,
        val accent: Boolean = false,
        val destructive: Boolean = false,
        val onClick: () -> Unit
    )

    private val scrim = View(context)
    private val card = LinearLayout(context)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var interactiveScrim = false
    private var showToken = 0

    var onOpened: (() -> Unit)? = null
    var onDismissed: (() -> Unit)? = null

    val isOpen: Boolean get() = visibility == VISIBLE

    init {
        visibility = GONE
        elevation = dp(28).toFloat()
        clipChildren = false
        clipToPadding = false

        scrim.apply {
            setBackgroundColor(0x00000000)
            isClickable = false
            setOnClickListener { dismiss() }
        }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        card.apply {
            orientation = LinearLayout.VERTICAL
            elevation = dp(18).toFloat()
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isClickable = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        addView(card, LayoutParams(dp(276), LayoutParams.WRAP_CONTENT))
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen) return false
        if (!interactiveScrim) {
            // While finger is still held down after long-press arm, let touches pass straight through
            // to the underlying Home/Dock/Widget so dragging away starts with zero friction.
            return false
        }
        return super.dispatchTouchEvent(ev)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        if (isOpen) {
            styleCardContainer()
        }
    }

    private fun styleCardContainer() {
        val bgAlpha = if (palette.isNightMode) 0xE6 else 0xF5
        card.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor((bgAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(dp(1), (0x36 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
    }

    private fun scrimTintColor(): Int =
        if (palette.isNightMode) 0x30000000 else 0x1E000000

    fun promoteToInteractive() {
        if (!isOpen) return
        interactiveScrim = true
        scrim.isClickable = true
    }

    fun showAppPopup(
        anchorRect: Rect,
        entry: AppEntry,
        isOnHome: Boolean,
        shortcutsCollapsed: Boolean,
        onToggleShortcutsCollapsed: (Boolean) -> Unit,
        onMoveClick: () -> Unit,
        onCustomizeClick: () -> Unit,
        onInfoClick: () -> Unit,
        onToggleHomeClick: () -> Unit,
        onUninstallClick: () -> Unit,
        onLaunchShortcut: (ShortcutInfo) -> Unit,
        onPinShortcut: (ShortcutInfo) -> Unit,
        onAddInlineWidget: (AppWidgetProviderInfo) -> Unit
    ) {
        val token = ++showToken
        val actions = ArrayList<QuickAction>(5)
        if (isOnHome) {
            actions += QuickAction(R.drawable.ic_reorder, "Move", accent = true) {
                dismissImmediate()
                onMoveClick()
            }
        }
        actions += QuickAction(R.drawable.ic_tune, "Edit", accent = !isOnHome) {
            dismissImmediate()
            onCustomizeClick()
        }
        actions += QuickAction(R.drawable.ic_info, "Info") {
            dismissImmediate()
            onInfoClick()
        }
        actions += QuickAction(
            iconRes = if (isOnHome) R.drawable.ic_close else R.drawable.ic_add,
            label = if (isOnHome) "Remove" else "Pin",
            destructive = isOnHome
        ) {
            dismissImmediate()
            onToggleHomeClick()
        }
        actions += QuickAction(R.drawable.ic_delete, "Uninstall", destructive = true) {
            dismissImmediate()
            onUninstallClick()
        }

        val widgetsHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
        }
        val shortcutsHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
        }

        showBasePopup(
            anchorRect = anchorRect,
            title = entry.label,
            actions = actions,
            extraViews = listOf(widgetsHost, shortcutsHost)
        )

        // Load inline widgets (iOS / ColorOS style) + Android 17 collapsible dynamic shortcuts asynchronously
        val appCtx = context.applicationContext
        bgExecutor.execute {
            val widgets = loadAppWidgets(appCtx, entry.key.packageName)
            val shortcuts = loadAppShortcuts(appCtx, entry)
            mainHandler.post {
                if (token != showToken || !isOpen) return@post
                if (widgets.isNotEmpty()) {
                    populateInlineWidgetsStrip(widgetsHost, widgets, onAddInlineWidget)
                    widgetsHost.visibility = VISIBLE
                }
                if (shortcuts.isNotEmpty()) {
                    populateCollapsibleShortcuts(
                        container = shortcutsHost,
                        shortcuts = shortcuts,
                        initiallyCollapsed = shortcutsCollapsed,
                        onToggleCollapsed = onToggleShortcutsCollapsed,
                        onLaunchShortcut = onLaunchShortcut,
                        onPinShortcut = onPinShortcut
                    )
                    shortcutsHost.visibility = VISIBLE
                }
                positionCardNearAnchor(anchorRect)
            }
        }
    }

    fun showFolderPopup(
        anchorRect: Rect,
        folder: WorkspaceItem.Folder,
        onMoveClick: () -> Unit,
        onToggleLargeFolder: () -> Unit,
        onToggleCoverMode: () -> Unit,
        onAddAppsClick: () -> Unit,
        onUngroupClick: () -> Unit,
        onRemoveClick: () -> Unit,
        onSwitchSmartModeClick: (() -> Unit)? = null
    ) {
        ++showToken
        val actions = if (folder.isSmartFolder) {
            listOfNotNull(
                QuickAction(R.drawable.ic_reorder, "Move", accent = true) {
                    dismissImmediate()
                    onMoveClick()
                },
                QuickAction(
                    iconRes = R.drawable.ic_widgets,
                    label = if (folder.isLargeFolder) "1×1" else "2×2",
                    accent = folder.isLargeFolder
                ) {
                    dismissImmediate()
                    onToggleLargeFolder()
                },
                onSwitchSmartModeClick?.let { cb ->
                    QuickAction(R.drawable.ic_sparkle, "Mode") {
                        dismissImmediate()
                        cb()
                    }
                },
                QuickAction(R.drawable.ic_delete, "Remove", destructive = true) {
                    dismissImmediate()
                    onRemoveClick()
                }
            )
        } else {
            listOf(
                QuickAction(R.drawable.ic_reorder, "Move", accent = true) {
                    dismissImmediate()
                    onMoveClick()
                },
                QuickAction(
                    iconRes = R.drawable.ic_widgets,
                    label = if (folder.isLargeFolder) "1×1" else "2×2",
                    accent = folder.isLargeFolder
                ) {
                    dismissImmediate()
                    onToggleLargeFolder()
                },
                QuickAction(R.drawable.ic_add, "Add") {
                    dismissImmediate()
                    onAddAppsClick()
                },
                QuickAction(R.drawable.ic_apps, "Ungroup") {
                    dismissImmediate()
                    onUngroupClick()
                },
                QuickAction(R.drawable.ic_delete, "Remove", destructive = true) {
                    dismissImmediate()
                    onRemoveClick()
                }
            )
        }

        val coverToggleRow = OrbitUi.sheetActionRow(
            context = context,
            palette = palette,
            iconRes = R.drawable.ic_sparkle,
            title = if (folder.isCoverFolder) "Disable Cover Mode" else "Enable Cover Mode",
            subtitle = context.getString(R.string.ws_tap_launches_1st_app_swipe_up_opens_folder),
            pos = OrbitUi.SegmentPos.SINGLE,
            tintPrimary = folder.isCoverFolder,
            bottomMarginDp = 0
        ) {
            dismissImmediate()
            onToggleCoverMode()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        showBasePopup(
            anchorRect = anchorRect,
            title = if (folder.isSmartFolder) {
                "${folder.title} • Live"
            } else {
                "${folder.title} • ${folder.apps.size}"
            },
            actions = actions,
            extraViews = if (folder.isLargeFolder || folder.isSmartFolder) emptyList() else listOf(coverToggleRow)
        )
    }

    fun showShortcutPopup(
        anchorRect: Rect,
        shortcut: WorkspaceItem.Shortcut,
        isInDock: Boolean,
        onMoveClick: () -> Unit,
        onRenameClick: () -> Unit,
        onToggleDockClick: () -> Unit,
        onRemoveClick: () -> Unit
    ) {
        ++showToken
        val actions = listOf(
            QuickAction(R.drawable.ic_reorder, "Move", accent = true) {
                dismissImmediate()
                onMoveClick()
            },
            QuickAction(R.drawable.ic_tune, "Rename") {
                dismissImmediate()
                onRenameClick()
            },
            QuickAction(R.drawable.ic_apps, if (isInDock) "Unpin" else "Dock") {
                dismissImmediate()
                onToggleDockClick()
            },
            QuickAction(R.drawable.ic_delete, "Remove", destructive = true) {
                dismissImmediate()
                onRemoveClick()
            }
        )
        showBasePopup(anchorRect, shortcut.label, actions, emptyList())
    }

    fun showWidgetPopup(
        anchorRect: Rect,
        title: String,
        widgetItem: HomeWidgetItem,
        canConfigure: Boolean,
        onResizeClick: () -> Unit,
        onStackAddClick: () -> Unit,
        onConfigureClick: () -> Unit,
        onRemoveClick: () -> Unit,
        onToggleSmartRotate: (() -> Unit)? = null,
        onCycleNextInStack: (() -> Unit)? = null
    ) {
        ++showToken
        val actions = ArrayList<QuickAction>(4)
        actions += QuickAction(R.drawable.ic_reorder, "Resize", accent = true) {
            dismissImmediate()
            onResizeClick()
        }
        actions += QuickAction(R.drawable.ic_add, "Stack +") {
            dismissImmediate()
            onStackAddClick()
        }
        if (canConfigure) {
            actions += QuickAction(R.drawable.ic_tune, "Setup") {
                dismissImmediate()
                onConfigureClick()
            }
        }
        actions += QuickAction(R.drawable.ic_delete, "Remove", destructive = true) {
            dismissImmediate()
            onRemoveClick()
        }
        val extraViews = ArrayList<View>(2)
        if (widgetItem.widgetIds.size > 1 && (onToggleSmartRotate != null || onCycleNextInStack != null)) {
            palette = OrbitTheme.resolve(context)
            val rowDefs = ArrayList<Pair<Triple<Int, String, Pair<String, Boolean>>, () -> Unit>>(2)
            if (onToggleSmartRotate != null) {
                val smartOn = widgetItem.smartRotateEnabled
                rowDefs += Triple(
                    R.drawable.ic_sparkle,
                    if (smartOn) "Smart Rotate: On" else "Smart Rotate: Off",
                    (if (smartOn) "Auto-surfaces Calendar, Media & Weather" else "Manual swipe only • Tap to enable") to smartOn
                ) to onToggleSmartRotate
            }
            if (onCycleNextInStack != null) {
                val curIdx = widgetItem.activeIndex.coerceIn(0, widgetItem.widgetIds.lastIndex)
                rowDefs += Triple(
                    R.drawable.ic_next,
                    "Next in Stack (${curIdx + 1}/${widgetItem.widgetIds.size})",
                    "Swipe widget up/down anytime to cycle" to false
                ) to onCycleNextInStack
            }
            rowDefs.forEachIndexed { idx, (meta, handler) ->
                val (sub, tintPrimary) = meta.third
                val rowView = OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = meta.first,
                    title = meta.second,
                    subtitle = sub,
                    pos = OrbitUi.SegmentPos.forIndex(idx, rowDefs.size),
                    tintPrimary = tintPrimary,
                    bottomMarginDp = if (idx < rowDefs.lastIndex) 2 else 0
                ) {
                    dismissImmediate()
                    handler()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx == 0) topMargin = dp(8)
                        if (idx < rowDefs.lastIndex) bottomMargin = dp(2)
                    }
                }
                extraViews += rowView
            }
        }
        val stackSuffix = if (widgetItem.widgetIds.size > 1) " • Stack (${widgetItem.widgetIds.size})" else ""
        showBasePopup(
            anchorRect = anchorRect,
            title = "$title (${widgetItem.colSpan}×${widgetItem.rowSpan})$stackSuffix",
            actions = actions,
            extraViews = extraViews
        )
    }

    private fun showBasePopup(
        anchorRect: Rect,
        title: String,
        actions: List<QuickAction>,
        extraViews: List<View>
    ) {
        palette = OrbitTheme.resolve(context)
        styleCardContainer()
        card.removeAllViews()

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(8))
        }
        val titleView = TextView(context).apply {
            text = title
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        val dragHint = TextView(context).apply {
            text = context.getString(R.string.ws_drag_anytime)
            textSize = 11f
            setTextColor(palette.onSurfaceVariant)
        }
        headerRow.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
        headerRow.addView(dragHint)
        card.addView(headerRow)

        val actionBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.forEachIndexed { idx, action ->
            val btn = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                minimumHeight = dp(52)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                val fill = when {
                    action.accent -> palette.primaryContainer
                    action.destructive -> palette.errorContainer
                    else -> palette.surfaceContainerHighest
                }
                val fg = when {
                    action.accent -> palette.onPrimaryContainer
                    action.destructive -> palette.onErrorContainer
                    else -> palette.onSurface
                }
                background = OrbitUi.rippleCard(fill, dp(14).toFloat(), palette)
                val iv = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, action.iconRes))
                    setColorFilter(fg)
                }
                val tv = TextView(context).apply {
                    text = action.label
                    textSize = 11f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(fg)
                    setPadding(0, dp(3), 0, 0)
                }
                addView(iv, LinearLayout.LayoutParams(dp(18), dp(18)))
                addView(tv)
                setOnClickListener { action.onClick() }
            }
            actionBar.addView(
                btn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < actions.lastIndex) marginEnd = dp(4)
                }
            )
        }
        card.addView(actionBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        extraViews.forEach { card.addView(it) }

        interactiveScrim = false
        scrim.isClickable = false
        scrim.setBackgroundColor(scrimTintColor())

        visibility = VISIBLE
        onOpened?.invoke()
        bringToFront()
        positionCardNearAnchor(anchorRect)

        SpringPhysics.cancel(scrim, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.ALPHA)
        scrim.alpha = 0f
        card.scaleX = 0.86f
        card.scaleY = 0.86f
        card.alpha = 0f
        SpringPhysics.animate(scrim, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_HIGH)
    }

    private fun populateInlineWidgetsStrip(
        container: LinearLayout,
        widgets: List<AppWidgetProviderInfo>,
        onAddInlineWidget: (AppWidgetProviderInfo) -> Unit
    ) {
        container.removeAllViews()
        val label = TextView(context).apply {
            text = context.getString(R.string.ws_add_widget)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            setPadding(dp(4), dp(8), dp(4), dp(4))
        }
        container.addView(label)

        val scroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        widgets.take(5).forEachIndexed { idx, info ->
            val cols = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellWidth > 0) {
                info.targetCellWidth
            } else {
                ((info.minWidth + 30) / 70f).roundToInt().coerceIn(1, 4)
            }
            val rows = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellHeight > 0) {
                info.targetCellHeight
            } else {
                ((info.minHeight + 30) / 70f).roundToInt().coerceIn(1, 4)
            }
            val wName = runCatching { info.loadLabel(context.packageManager) }.getOrDefault("Widget")
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = dp(40)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
                val badge = TextView(context).apply {
                    text = "${cols}×${rows}"
                    textSize = 11f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onPrimaryContainer)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(palette.primaryContainer)
                    }
                }
                val nameTv = TextView(context).apply {
                    text = wName
                    textSize = 12f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(palette.onSurface)
                    setPadding(dp(6), 0, 0, 0)
                }
                addView(badge)
                addView(nameTv)
                setOnClickListener {
                    dismissImmediate()
                    onAddInlineWidget(info)
                }
            }
            row.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx < widgets.lastIndex) marginEnd = dp(6)
                }
            )
        }
        scroller.addView(row)
        container.addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun populateCollapsibleShortcuts(
        container: LinearLayout,
        shortcuts: List<ShortcutInfo>,
        initiallyCollapsed: Boolean,
        onToggleCollapsed: (Boolean) -> Unit,
        onLaunchShortcut: (ShortcutInfo) -> Unit,
        onPinShortcut: (ShortcutInfo) -> Unit
    ) {
        container.removeAllViews()
        var collapsed = initiallyCollapsed

        val listBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (collapsed) GONE else VISIBLE
        }

        val toggleHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = dp(36)
            setPadding(dp(4), dp(8), dp(4), dp(4))
        }
        val headerLabel = TextView(context).apply {
            text = "Shortcuts (${shortcuts.size})"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
        }
        val chevron = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_right))
            setColorFilter(palette.onSurfaceVariant)
            rotation = if (collapsed) 0f else 90f
        }
        toggleHeader.addView(headerLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toggleHeader.addView(chevron, LinearLayout.LayoutParams(dp(18), dp(18)))
        toggleHeader.setOnClickListener {
            collapsed = !collapsed
            listBox.visibility = if (collapsed) GONE else VISIBLE
            chevron.animate().rotation(if (collapsed) 0f else 90f).setDuration(140L).start()
            onToggleCollapsed(collapsed)
        }

        shortcuts.forEachIndexed { idx, sc ->
            val label = (sc.shortLabel ?: sc.longLabel)?.toString().orEmpty()
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = dp(44)
                setPadding(dp(10), dp(6), dp(8), dp(6))
                background = OrbitUi.segmentedCard(
                    fillColor = palette.surfaceContainerHighest,
                    pos = OrbitUi.SegmentPos.forIndex(idx, shortcuts.size),
                    largePx = dp(14).toFloat(),
                    smallPx = dp(4).toFloat(),
                    palette = palette
                )
                setOnClickListener {
                    dismissImmediate()
                    onLaunchShortcut(sc)
                }
            }
            val icon = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_sparkle))
                setColorFilter(palette.primary)
            }
            val tv = TextView(context).apply {
                text = label
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurface)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val pinBtn = TextView(context).apply {
                text = context.getString(R.string.ws_pin)
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = OrbitUi.rippleCard(palette.primaryContainer, dp(12).toFloat(), palette)
                setOnClickListener {
                    dismissImmediate()
                    onPinShortcut(sc)
                }
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) })
            row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            row.addView(pinBtn)
            listBox.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx < shortcuts.lastIndex) bottomMargin = dp(2)
                }
            )
        }

        container.addView(toggleHeader)
        container.addView(listBox)
    }

    private fun positionCardNearAnchor(anchorRect: Rect) {
        val winLoc = IntArray(2)
        getLocationInWindow(winLoc)
        val availW = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val availH = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

        val cardW = dp(292).coerceAtMost(availW - dp(24))
        card.measure(
            MeasureSpec.makeMeasureSpec(cardW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(availH - dp(80), MeasureSpec.AT_MOST)
        )
        val cardH = card.measuredHeight.coerceAtLeast(dp(110))
        val lp = card.layoutParams as LayoutParams
        if (lp.width != cardW) {
            lp.width = cardW
            card.layoutParams = lp
        }

        val anchorCenterX = anchorRect.exactCenterX() - winLoc[0]
        val anchorTop = (anchorRect.top - winLoc[1]).toFloat()
        val anchorBottom = (anchorRect.bottom - winLoc[1]).toFloat()
        val margin = dp(12).toFloat()

        val targetX = (anchorCenterX - cardW * 0.5f).coerceIn(margin, (availW - cardW - margin).coerceAtLeast(margin))
        val aboveY = anchorTop - cardH - dp(10)
        val belowY = anchorBottom + dp(10)
        val safeTop = dp(56).toFloat()
        val safeBottom = (availH - cardH - dp(36)).toFloat().coerceAtLeast(safeTop)

        val placeAbove = aboveY >= safeTop
        val targetY = (if (placeAbove) aboveY else belowY).coerceIn(safeTop, safeBottom)

        card.pivotX = (anchorCenterX - targetX).coerceIn(dp(24).toFloat(), (cardW - dp(24)).toFloat())
        card.pivotY = if (placeAbove) cardH.toFloat() else 0f
        card.translationX = targetX
        card.translationY = targetY
    }

    fun dismiss() {
        if (!isOpen) return
        val dismissToken = ++showToken
        interactiveScrim = false
        scrim.isClickable = false
        SpringPhysics.animate(scrim, DynamicAnimation.ALPHA, 0f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 0.88f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 0.88f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(
            card,
            DynamicAnimation.ALPHA,
            0f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            onEnd = { canceled ->
                if (canceled || dismissToken != showToken) return@animate
                visibility = GONE
                scrim.alpha = 0f
                card.alpha = 1f
                card.scaleX = 1f
                card.scaleY = 1f
                onDismissed?.invoke()
            }
        )
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacksAndMessages(null)
        SpringPhysics.cancel(scrim, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.ALPHA)
        super.onDetachedFromWindow()
    }

    fun dismissImmediate() {
        if (!isOpen) return
        ++showToken
        interactiveScrim = false
        scrim.isClickable = false
        SpringPhysics.cancel(scrim, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.ALPHA)
        visibility = GONE
        scrim.alpha = 0f
        card.alpha = 1f
        card.scaleX = 1f
        card.scaleY = 1f
        onDismissed?.invoke()
    }

    private fun loadAppWidgets(appContext: Context, packageName: String): List<AppWidgetProviderInfo> {
        val mgr = AppWidgetManager.getInstance(appContext)
        val userMgr = appContext.getSystemService(UserManager::class.java)
        val profiles = runCatching { userMgr?.userProfiles }.getOrNull().orEmpty()
        val out = LinkedHashMap<String, AppWidgetProviderInfo>()
        for (profile in profiles) {
            val list = runCatching { mgr.getInstalledProvidersForProfile(profile) }.getOrDefault(emptyList())
            for (info in list) {
                if (info.provider.packageName == packageName) {
                    out.putIfAbsent(info.provider.flattenToShortString(), info)
                }
            }
        }
        return out.values.toList()
    }

    private fun loadAppShortcuts(appContext: Context, entry: AppEntry): List<ShortcutInfo> {
        val la = appContext.getSystemService(LauncherApps::class.java) ?: return emptyList()
        if (!runCatching { la.hasShortcutHostPermission() }.getOrDefault(false)) return emptyList()
        return runCatching {
            val query = LauncherApps.ShortcutQuery()
                .setPackage(entry.key.packageName)
                .setQueryFlags(
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                )
            la.getShortcuts(query, entry.user ?: Process.myUserHandle())
                .orEmpty()
                .filter { !(it.shortLabel ?: it.longLabel)?.toString().isNullOrBlank() }
                .take(3)
        }.getOrDefault(emptyList())
    }


    private companion object {
        val bgExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "OrbitAnchoredPopup").apply { isDaemon = true }
        }
    }
}
