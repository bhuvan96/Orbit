package com.orbit.launcher.workspace

import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Hardware-blurred Material 3 Folder modal with inline title editing, app additions,
 * and expressive long-press actions per app.
 */
class FolderOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val scrim = View(context)
    private val card = LinearLayout(context)
    private val header = LinearLayout(context)
    private val titleEdit = EditText(context)
    private val actionsRow = LinearLayout(context)
    private val smartSubtitleView = TextView(context)
    private val emptyStateBox = LinearLayout(context)
    private val coverBtn = TextView(context)
    private val ungroupBtn = TextView(context)
    private val addBtn = ImageView(context)
    private val closeBtn = ImageView(context)
    private val grid = GridLayout(context)

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var currentFolder: WorkspaceItem.Folder? = null
    private var lastAnchorRect: Rect? = null
    private var armedEntry: AppEntry? = null
    private var armedTile: IconTileView? = null
    private var armedDownX = 0f
    private var armedDownY = 0f

    var onBlurProgress: ((Float) -> Unit)? = null
    var onRenameFolder: ((String, String) -> Unit)? = null
    var onToggleCoverMode: ((WorkspaceItem.Folder) -> Unit)? = null
    var onAppClick: ((AppEntry, View) -> Unit)? = null
    var onAppSwipeUp: ((AppEntry, View) -> Unit)? = null
    var onAddAppsToFolder: ((WorkspaceItem.Folder) -> Unit)? = null
    var onUngroupFolder: ((WorkspaceItem.Folder) -> Unit)? = null
    var onMoveOutOfFolder: ((String, AppEntry) -> Unit)? = null
    var onRemoveFromFolder: ((String, AppEntry) -> Unit)? = null
    var onBeginFolderDrag: ((String, AppEntry, IconTileView, Float, Float, Float, Float) -> Boolean)? = null
    var onAppInfo: ((AppEntry) -> Unit)? = null
    var onClosed: (() -> Unit)? = null

    private var closing = false

    val isOpen: Boolean get() = visibility == VISIBLE && !closing

    init {
        visibility = GONE
        isClickable = true

        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scrim.setOnClickListener { close() }

        card.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            elevation = dp(12).toFloat()
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        header.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, 0, dp(2))
        }
        titleEdit.apply {
            background = null
            textSize = 18f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    commitRename()
                    clearFocus()
                    true
                } else false
            }
        }
        coverBtn.apply {
            text = context.getString(R.string.ws_cover)
            textSize = 12f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val coverWrap = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = context.getString(R.string.ws_toggle_folder_cover_mode)
            setOnClickListener {
                val folder = currentFolder ?: return@setOnClickListener
                val toggled = folder.copy(isCoverFolder = !folder.isCoverFolder)
                currentFolder = toggled
                updateCoverButtonUi(toggled.isCoverFolder)
                onToggleCoverMode?.invoke(folder)
            }
            addView(
                coverBtn,
                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
        }
        ungroupBtn.apply {
            text = context.getString(R.string.ws_ungroup)
            textSize = 12f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val ungroupWrap = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = context.getString(R.string.ws_ungroup_folder)
            setOnClickListener {
                val folder = currentFolder ?: return@setOnClickListener
                close()
                onUngroupFolder?.invoke(folder)
            }
            addView(
                ungroupBtn,
                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
        }
        addBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_add))
            contentDescription = context.getString(R.string.ws_add_apps_to_folder)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                val folder = currentFolder ?: return@setOnClickListener
                close()
                onAddAppsToFolder?.invoke(folder)
            }
        }
        closeBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            contentDescription = context.getString(R.string.ws_close_folder)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { close() }
        }
        header.addView(titleEdit, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(4)
        })
        header.addView(addBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(48), dp(48)))

        actionsRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), dp(4))
        }
        actionsRow.addView(
            coverWrap,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
                marginEnd = dp(8)
            }
        )
        actionsRow.addView(ungroupWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))

        smartSubtitleView.apply {
            textSize = 12f
            setPadding(dp(6), 0, dp(6), dp(8))
            visibility = GONE
        }

        card.addView(header)
        card.addView(smartSubtitleView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(actionsRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        grid.columnCount = 3
        card.addView(grid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(emptyStateBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        addView(
            card,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                marginStart = dp(24)
                marginEnd = dp(24)
            }
        )

        applyPalette(palette)
    }

    fun applyPalette(palette: OrbitPalette, blurActive: Boolean = OrbitUi.blurEnabled) {
        this.palette = palette
        scrim.setBackgroundColor(OrbitUi.overlayScrimColor(palette, OrbitUi.OverlayScrimStyle.MODAL_CARD, blurActive))
        card.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(28).toFloat(),
            strokePx = dp(1),
            elevated = false,
            blurActive = blurActive
        )
        titleEdit.setTextColor(palette.onSurface)
        updateCoverButtonUi(currentFolder?.isCoverFolder == true)
        ungroupBtn.setTextColor(palette.onSurface)
        ungroupBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(16).toFloat(), palette)
        addBtn.setColorFilter(palette.primary)
        addBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(24).toFloat(), palette)
        closeBtn.setColorFilter(palette.onSurfaceVariant)
        closeBtn.background = OrbitUi.rippleCard(0x00000000, dp(24).toFloat(), palette)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val maxCardW = dp(460)
        val lp = card.layoutParams as? LayoutParams ?: return
        val desiredW = if (w > maxCardW + dp(48)) maxCardW else LayoutParams.MATCH_PARENT
        if (lp.width != desiredW) {
            lp.width = desiredW
            lp.gravity = Gravity.CENTER
            card.layoutParams = lp
        }
    }

    fun open(
        folder: WorkspaceItem.Folder,
        layout: OrbitLayout,
        catalog: AppCatalog,
        iconPipeline: IconPipeline,
        prefs: OrbitPrefs,
        badges: Map<String, Int>,
        anchorRect: Rect? = null,
        overrideEntries: List<AppEntry>? = null,
        smartSubtitle: String? = null,
        smartEmptyText: String? = null
    ) {
        PlatformCapabilities.requestHighRefreshRate(this)
        currentFolder = folder
        lastAnchorRect = anchorRect?.let { Rect(it) }
        armedEntry = null
        armedTile = null
        titleEdit.setText(folder.title)
        titleEdit.isEnabled = !folder.isSmartFolder
        addBtn.visibility = if (folder.isSmartFolder) GONE else VISIBLE
        actionsRow.visibility = if (folder.isSmartFolder) GONE else VISIBLE
        if (folder.isSmartFolder && !smartSubtitle.isNullOrBlank()) {
            smartSubtitleView.text = smartSubtitle
            smartSubtitleView.setTextColor(palette.onSurfaceVariant)
            smartSubtitleView.visibility = VISIBLE
        } else {
            smartSubtitleView.visibility = GONE
        }
        updateCoverButtonUi(folder.isCoverFolder)
        grid.removeAllViews()
        val resolvedEntries = overrideEntries ?: folder.apps.mapNotNull { catalog.find(it) }
        if (folder.isSmartFolder && resolvedEntries.isEmpty()) {
            grid.visibility = GONE
            emptyStateBox.removeAllViews()
            emptyStateBox.apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(24), dp(16), dp(20))
                visibility = VISIBLE
                addView(ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
                    setColorFilter(palette.primary)
                }, LinearLayout.LayoutParams(dp(40), dp(40)))
                addView(TextView(context).apply {
                    text = smartEmptyText ?: "All Clear ✓"
                    textSize = 15f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                    setPadding(0, dp(10), 0, 0)
                })
            }
        } else {
            emptyStateBox.visibility = GONE
            grid.visibility = VISIBLE
            grid.columnCount = if (resolvedEntries.size <= 4) 2 else 3
            for (entry in resolvedEntries) {
                val tile = IconTileView(context)
                tile.enableLongPressDrag = !folder.isSmartFolder && onBeginFolderDrag != null
                tile.onLongPressArmed = {
                    armedEntry = entry
                    armedTile = tile
                    requestDisallowInterceptTouchEvent(true)
                }
                val hasPopup = layout.hasPopupWidgetOrPending(entry.key.storageKey)
                tile.bindApp(
                    entry = entry,
                    iconPipeline = iconPipeline,
                    palette = palette,
                    prefs = prefs,
                    badgeCount = badges[entry.key.packageName] ?: 0,
                    hasPopupWidget = hasPopup,
                    showLabel = true,
                    iconSizeDp = 56,
                    onSurfaceLabel = true
                )
                tile.onClick = {
                    close()
                    onAppClick?.invoke(entry, tile)
                }
                tile.onSwipeUp = if (hasPopup) {
                    {
                        close()
                        onAppSwipeUp?.invoke(entry, tile)
                    }
                } else null
                tile.onLongPress = {
                    armedEntry = null
                    armedTile = null
                    if (folder.isSmartFolder) {
                        onAppInfo?.invoke(entry)
                    } else {
                        showFolderAppMenu(folder, entry)
                    }
                }
                val lp = GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                }
                grid.addView(tile, lp)
            }
        }

        closing = false
        scrim.isClickable = true
        visibility = VISIBLE
        OrbitUi.haptic(this, HapticPreset.GESTURE_START)

        val (startDx, startDy) = computeAnchorDelta(anchorRect)
        alpha = 0f
        card.scaleX = if (anchorRect != null) 0.34f else 0.85f
        card.scaleY = if (anchorRect != null) 0.34f else 0.85f
        card.translationX = startDx
        card.translationY = startDy

        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.TRANSLATION_X, 0f, dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            card,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
        )
    }

    fun close() {
        if (visibility != VISIBLE || closing) return
        closing = true
        scrim.isClickable = false
        PlatformCapabilities.requestHighRefreshRate(this)
        commitRename()

        val anchor = lastAnchorRect
        val (endDx, endDy) = computeAnchorDelta(anchor)
        val endScale = if (anchor != null) 0.36f else 0.88f

        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, endScale, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, endScale, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.TRANSLATION_X, endDx, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.TRANSLATION_Y, endDy, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            0f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            onUpdate = { v -> if (closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) },
            onEnd = { canceled ->
                PlatformCapabilities.clearRefreshRateHint(this)
                if (!canceled && closing) {
                    closing = false
                    visibility = GONE
                    alpha = 1f
                    card.scaleX = 1f
                    card.scaleY = 1f
                    card.translationX = 0f
                    card.translationY = 0f
                    onBlurProgress?.invoke(0f)
                    onClosed?.invoke()
                }
            }
        )
    }

    fun finishCloseImmediate() {
        if (!closing) return
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_Y)
        PlatformCapabilities.clearRefreshRateHint(this)
        closing = false
        visibility = GONE
        alpha = 1f
        card.scaleX = 1f
        card.scaleY = 1f
        card.translationX = 0f
        card.translationY = 0f
        onBlurProgress?.invoke(0f)
        onClosed?.invoke()
    }

    fun onPredictiveBackStart() {
        if (!isOpen) return
        PlatformCapabilities.requestHighRefreshRate(this)
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_Y)
    }

    fun onPredictiveBackProgress(progress: Float, fromLeftEdge: Boolean) {
        if (!isOpen) return
        val p = progress.coerceIn(0f, 1f)
        val (anchorDx, anchorDy) = computeAnchorDelta(lastAnchorRect)
        val dir = if (fromLeftEdge) 1f else -1f
        val scale = 1f - 0.16f * p
        card.scaleX = scale
        card.scaleY = scale
        card.translationX = anchorDx * 0.25f * p + dir * dp(18) * p
        card.translationY = anchorDy * 0.25f * p
        val nextAlpha = (1f - 0.38f * p).coerceIn(0.4f, 1f)
        alpha = nextAlpha
        onBlurProgress?.invoke(nextAlpha)
    }

    fun onPredictiveBackCancel() {
        if (!isOpen) return
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.TRANSLATION_X, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            card,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
        )
    }

    private fun computeAnchorDelta(anchorRect: Rect?): Pair<Float, Float> {
        if (anchorRect == null || anchorRect.isEmpty) return 0f to 0f
        val winLoc = IntArray(2)
        getLocationInWindow(winLoc)
        val w = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        val h = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        val centerX = winLoc[0] + w * 0.5f
        val centerY = winLoc[1] + h * 0.5f
        val dx = (anchorRect.exactCenterX() - centerX).coerceIn(-w * 0.45f, w * 0.45f)
        val dy = (anchorRect.exactCenterY() - centerY).coerceIn(-h * 0.45f, h * 0.45f)
        return dx to dy
    }

    private fun updateCoverButtonUi(isCover: Boolean) {
        coverBtn.background = OrbitUi.rippleCard(
            fillColor = if (isCover) palette.primaryContainer else palette.surfaceContainerHighest,
            radiusPx = dp(16).toFloat(),
            palette = palette
        )
        coverBtn.setTextColor(if (isCover) palette.onPrimaryContainer else palette.onSurface)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                armedEntry = null
                armedTile = null
                armedDownX = ev.x
                armedDownY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
                val entry = armedEntry
                val tile = armedTile
                val folder = currentFolder
                if (entry != null && tile != null && folder != null) {
                    val dx = ev.x - armedDownX
                    val dy = ev.y - armedDownY
                    if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) {
                        armedEntry = null
                        armedTile = null
                        tile.cancelPendingLongPress()
                        val selfWin = IntArray(2)
                        val tileWin = IntArray(2)
                        getLocationInWindow(selfWin)
                        tile.getLocationInWindow(tileWin)
                        val offsetX = (selfWin[0] + armedDownX - tileWin[0]).coerceIn(0f, tile.width.toFloat())
                        val offsetY = (selfWin[1] + armedDownY - tileWin[1]).coerceIn(0f, tile.height.toFloat())
                        val started = onBeginFolderDrag?.invoke(
                            folder.id,
                            entry,
                            tile,
                            ev.rawX,
                            ev.rawY,
                            offsetX,
                            offsetY
                        ) == true
                        if (started) {
                            close()
                            return true
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                armedEntry = null
                armedTile = null
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    private fun commitRename() {
        val folder = currentFolder ?: return
        if (folder.isSmartFolder) return
        val next = titleEdit.text?.toString()?.trim().orEmpty()
        if (next.isNotEmpty() && next != folder.title) {
            onRenameFolder?.invoke(folder.id, next)
        }
    }

    private fun showFolderAppMenu(folder: WorkspaceItem.Folder, entry: AppEntry) {
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = entry.label,
            subtitle = "In ${folder.title}"
        ) { sheet, col ->
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_apps,
                    title = context.getString(R.string.ws_move_to_home_screen),
                    pos = OrbitUi.SegmentPos.TOP,
                    tintPrimary = true
                ) {
                    sheet.dismiss()
                    close()
                    onMoveOutOfFolder?.invoke(folder.id, entry)
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_delete,
                    title = context.getString(R.string.ws_remove_from_folder),
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    sheet.dismiss()
                    close()
                    onRemoveFromFolder?.invoke(folder.id, entry)
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_info,
                    title = context.getString(R.string.ws_app_info),
                    pos = OrbitUi.SegmentPos.BOTTOM
                ) {
                    sheet.dismiss()
                    close()
                    onAppInfo?.invoke(entry)
                }
            )
        }.show()
    }

}
