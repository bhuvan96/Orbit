package com.orbit.launcher.workspace

import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ExpressiveIconShapes
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.IconShape
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 2x2 live mini-icon folder drawable rendered inside the active Material 3 Expressive shape.
 */
class FolderIconDrawable(
    private val bgColor: Int,
    private val strokeColor: Int,
    private val shape: IconShape,
    private val miniBitmaps: List<Bitmap?>
) : Drawable() {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = strokeColor
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
    }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val side = minOf(b.width(), b.height()).coerceAtLeast(16)
        val path = ExpressiveIconShapes.getPath(shape, side)
        val dx = b.left + (b.width() - side) * 0.5f
        val dy = b.top + (b.height() - side) * 0.5f

        canvas.save()
        canvas.translate(dx, dy)
        canvas.drawPath(path, bgPaint)
        canvas.drawPath(path, strokePaint)
        canvas.clipPath(path)

        val w = side.toFloat()
        val pad = w * 0.17f
        val gap = w * 0.08f
        val cell = (w - pad * 2f - gap) / 2f
        for (i in 0 until minOf(4, miniBitmaps.size)) {
            val bmp = miniBitmaps[i] ?: continue
            if (bmp.isRecycled) continue
            val col = i % 2
            val row = i / 2
            val left = pad + col * (cell + gap)
            val top = pad + row * (cell + gap)
            rect.set(left, top, left + cell, top + cell)
            canvas.drawBitmap(bmp, null, rect, bmpPaint)
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = alpha
        bmpPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bmpPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Reusable lightweight icon tile supporting:
 * - Spring press feedback
 * - Tonal unread badge dot
 * - Tiny upward chevron indicator when a Pop-up Widget is bound
 * - Vertical swipe-up (>28dp) detection to open Pop-up Widget without breaking horizontal paging.
 */
class IconTileView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val iconFrame = FrameLayout(context)
    private val recentRing = View(context)
    private val mergeHighlight = View(context)
    private val mergeProgressRing = MergeProgressRingView(context)
    private val iconView = ImageView(context)
    private val removeBadge = ImageView(context)
    private val badgeDot = View(context)
    private val popupCue = ImageView(context)
    private val labelView = TextView(context)

    private val recentRingDrawable = GradientDrawable()
    private val badgeDotDrawable = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val removeBadgeDrawable = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val mergeHighlightDrawable = GradientDrawable()

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val swipeTriggerPx = 28f * resources.displayMetrics.density
    private val mainHandler get() = SHARED_MAIN_HANDLER
    private var lastSizedPx = -1
    private var lastSizedInnerPx = -1

    private var downX = 0f
    private var downY = 0f
    private var longPressArmed = false
    private var longPressFired = false
    private var swipeUpFired = false
    private var pressed = false
    private var editMode = false
    private var batchSelected = false
    private var onEditRemove: (() -> Unit)? = null

    var enableLongPressDrag: Boolean = false
    var useAnchoredPopupOnArm: Boolean = false
    var onClick: (() -> Unit)? = null
    var onLongPress: (() -> Unit)? = null
    var onLongPressArmed: (() -> Unit)? = null
    var onLongPressRelease: (() -> Unit)? = null
    var onSwipeUp: (() -> Unit)? = null

    private val openArmedMenuRunnable = Runnable {
        if (longPressArmed && !editMode && !useAnchoredPopupOnArm) {
            longPressArmed = false
            longPressFired = true
            pressed = false
            SpringPhysics.releaseBounce(this)
            onLongPress?.invoke()
        }
    }

    private val longPressRunnable = Runnable {
        if (pressed && !swipeUpFired && !editMode) {
            if (enableLongPressDrag) {
                longPressArmed = true
                OrbitUi.haptic(this, HapticPreset.LONG_PRESS)
                SpringPhysics.animate(
                    this,
                    DynamicAnimation.SCALE_X,
                    1.08f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = SpringForce.STIFFNESS_MEDIUM
                )
                SpringPhysics.animate(
                    this,
                    DynamicAnimation.SCALE_Y,
                    1.08f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = SpringForce.STIFFNESS_MEDIUM
                )
                onLongPressArmed?.invoke()
                if (!useAnchoredPopupOnArm) {
                    mainHandler.postDelayed(openArmedMenuRunnable, 380L)
                }
            } else {
                longPressFired = true
                pressed = false
                SpringPhysics.releaseBounce(this)
                OrbitUi.haptic(this, HapticPreset.LONG_PRESS)
                onLongPress?.invoke()
            }
        }
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(4), dp(3), dp(4), dp(3))
        clipChildren = false
        clipToPadding = false

        val iconSize = dp(59)
        recentRing.background = recentRingDrawable
        recentRing.visibility = GONE
        iconFrame.addView(recentRing, FrameLayout.LayoutParams(iconSize + dp(6), iconSize + dp(6), Gravity.CENTER))

        iconView.scaleType = ImageView.ScaleType.FIT_CENTER
        iconFrame.addView(iconView, FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER))

        mergeHighlight.background = mergeHighlightDrawable
        mergeHighlight.visibility = GONE
        iconFrame.addView(
            mergeHighlight,
            FrameLayout.LayoutParams(iconSize + dp(8), iconSize + dp(8), Gravity.CENTER)
        )

        mergeProgressRing.visibility = GONE
        iconFrame.addView(
            mergeProgressRing,
            FrameLayout.LayoutParams(iconSize + dp(10), iconSize + dp(10), Gravity.CENTER)
        )

        removeBadge.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            background = removeBadgeDrawable
            setPadding(dp(4), dp(4), dp(4), dp(4))
            elevation = dp(4).toFloat()
            visibility = GONE
            setOnClickListener {
                if (editMode) onEditRemove?.invoke()
            }
        }
        iconFrame.addView(
            removeBadge,
            FrameLayout.LayoutParams(dp(22), dp(22)).apply {
                gravity = Gravity.TOP or Gravity.START
            }
        )

        badgeDot.background = badgeDotDrawable
        badgeDot.visibility = GONE
        iconFrame.addView(
            badgeDot,
            FrameLayout.LayoutParams(dp(12), dp(12)).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(1)
                marginEnd = dp(1)
            }
        )

        popupCue.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_up))
            alpha = 0.85f
            visibility = GONE
        }
        iconFrame.addView(
            popupCue,
            FrameLayout.LayoutParams(dp(14), dp(14)).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = -dp(7)
            }
        )

        addView(iconFrame, LayoutParams(iconSize + dp(8), iconSize + dp(8)))

        labelView.apply {
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            includeFontPadding = true
            setPadding(0, 0, 0, dp(2))
            typeface = MEDIUM_TYPEFACE
        }
        addView(
            labelView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
        )
    }

    fun bindApp(
        entry: AppEntry,
        iconPipeline: IconPipeline,
        palette: OrbitPalette,
        prefs: OrbitPrefs,
        badgeCount: Int,
        hasPopupWidget: Boolean,
        showLabel: Boolean,
        iconSizeDp: Int = 59,
        onSurfaceLabel: Boolean = false,
        isSuggestedRecent: Boolean = false
    ) {
        val px = dp(iconSizeDp)
        val innerPx = if (isSuggestedRecent) (px * 0.84f).roundToInt() else px
        contentDescription = if (isSuggestedRecent) "${entry.label} (Recent)" else entry.label
        iconView.background = null
        iconView.clearColorFilter()
        iconView.setPadding(0, 0, 0, 0)
        applyIconFrameSizing(px, innerPx)

        if (isSuggestedRecent) {
            val ringSize = px + dp(4)
            recentRing.layoutParams = (recentRing.layoutParams as FrameLayout.LayoutParams).apply {
                width = ringSize
                height = ringSize
            }
            recentRingDrawable.apply {
                cornerRadius = innerPx * 0.315f + (ringSize - innerPx) / 2f
                setColor((0x1E shl 24) or (palette.primary and 0x00FFFFFF))
                setStroke(dp(2), (0xB8 shl 24) or (palette.primary and 0x00FFFFFF))
            }
            recentRing.visibility = VISIBLE
        } else {
            recentRing.visibility = GONE
        }

        iconPipeline.bind(iconView, entry, innerPx)

        gravity = if (showLabel) Gravity.CENTER_HORIZONTAL else Gravity.CENTER
        if (showLabel) {
            labelView.visibility = VISIBLE
            labelView.text = entry.label
            if (onSurfaceLabel) {
                labelView.setTextColor(palette.onSurface)
                labelView.setShadowLayer(0f, 0f, 0f, 0)
            } else {
                labelView.setTextColor(OrbitTheme.homeLabelColor(palette))
                labelView.setShadowLayer(4f, 0f, 1.5f, OrbitTheme.homeLabelShadowColor(palette))
            }
        } else {
            labelView.visibility = GONE
        }

        updateBadgeCount(badgeCount, palette)

        if (hasPopupWidget) {
            popupCue.visibility = VISIBLE
            popupCue.setColorFilter(if (onSurfaceLabel) palette.onSurfaceVariant else OrbitTheme.homeLabelColor(palette))
        } else {
            popupCue.visibility = GONE
        }
    }

    fun bindFolder(
        folder: WorkspaceItem.Folder,
        catalog: AppCatalog,
        iconPipeline: IconPipeline,
        palette: OrbitPalette,
        prefs: OrbitPrefs,
        badgeCount: Int,
        showLabel: Boolean,
        iconSizeDp: Int = 59,
        overrideEntries: List<AppEntry>? = null,
        smartEmptyLabel: String? = null
    ) {
        val px = dp(iconSizeDp)
        applyIconFrameSizing(px)
        recentRing.visibility = GONE
        contentDescription = folder.title

        val resolvedList = overrideEntries ?: folder.apps.mapNotNull { key -> catalog.find(key) }
        val entries: List<AppEntry?> = resolvedList.take(4)
        val coverEntry = if (folder.isCoverFolder) entries.firstOrNull { it != null } else null
        if (coverEntry != null) {
            iconView.background = null
            iconView.clearColorFilter()
            iconView.setPadding(0, 0, 0, 0)
            iconPipeline.bind(iconView, coverEntry, px)
            contentDescription = "${folder.title} (Cover: ${coverEntry.label})"
            popupCue.visibility = VISIBLE
            popupCue.setColorFilter(OrbitTheme.homeLabelColor(palette))
        } else if (folder.isSmartFolder && overrideEntries != null && overrideEntries.isEmpty()) {
            iconView.setTag(R.id.orbit_icon_tag, null)
            val bg = OrbitUi.frostedSurfaceFill(palette, elevated = false, blurActive = prefs.blurEnabled)
            val stroke = OrbitUi.frostedStrokeColor(palette)
            val pad = (px * 0.26f).roundToInt()
            iconView.setPadding(pad, pad, pad, pad)
            iconView.background = GradientDrawable().apply {
                cornerRadius = px * 0.315f
                setColor(bg)
                setStroke(dp(1), stroke)
            }
            iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
            iconView.setColorFilter(palette.primary)
            popupCue.visibility = GONE
        } else {
            iconView.background = null
            iconView.clearColorFilter()
            iconView.setPadding(0, 0, 0, 0)
            val folderTag = "folder_${folder.id}_${px}_${prefs.iconShape}_${prefs.themedIcons}_${prefs.autoMonochrome}_${palette.paletteHash}_${entries.joinToString(",") { it?.key?.storageKey.orEmpty() }}"
            iconView.setTag(R.id.orbit_icon_tag, folderTag)

            val bg = OrbitUi.frostedSurfaceFill(palette, elevated = false, blurActive = prefs.blurEnabled)
            val stroke = OrbitUi.frostedStrokeColor(palette)
            val cachedMinis = entries.map { entry ->
                entry?.let { iconPipeline.getCached(it, px / 2) }
            }
            iconView.setImageDrawable(FolderIconDrawable(bg, stroke, prefs.iconShape, cachedMinis))

            if (entries.any { it != null } && cachedMinis.zip(entries).any { (bmp, entry) -> entry != null && (bmp == null || bmp.isRecycled) }) {
                iconPipeline.loadFolderIconsAsync(entries, px / 2) { loaded ->
                    if (iconView.getTag(R.id.orbit_icon_tag) == folderTag) {
                        iconView.setImageDrawable(FolderIconDrawable(bg, stroke, prefs.iconShape, loaded))
                    }
                }
            }
            popupCue.visibility = GONE
        }

        gravity = if (showLabel) Gravity.CENTER_HORIZONTAL else Gravity.CENTER
        if (showLabel) {
            labelView.visibility = VISIBLE
            labelView.text = if (folder.isSmartFolder && overrideEntries != null && overrideEntries.isEmpty() && !smartEmptyLabel.isNullOrBlank()) {
                smartEmptyLabel
            } else {
                folder.title
            }
            labelView.setTextColor(OrbitTheme.homeLabelColor(palette))
            labelView.setShadowLayer(4f, 0f, 1.5f, OrbitTheme.homeLabelShadowColor(palette))
        } else {
            labelView.visibility = GONE
        }

        updateBadgeCount(badgeCount, palette)
    }

    fun bindShortcut(
        shortcut: WorkspaceItem.Shortcut,
        parentEntry: AppEntry?,
        iconPipeline: IconPipeline,
        palette: OrbitPalette,
        prefs: OrbitPrefs,
        badgeCount: Int,
        showLabel: Boolean,
        iconSizeDp: Int = 59
    ) {
        val px = dp(iconSizeDp)
        applyIconFrameSizing(px)
        recentRing.visibility = GONE
        popupCue.visibility = GONE
        iconView.background = null
        iconView.clearColorFilter()
        iconView.setPadding(0, 0, 0, 0)
        contentDescription = "${shortcut.label} shortcut"

        iconPipeline.bindShortcut(
            imageView = iconView,
            packageName = shortcut.packageName,
            shortcutId = shortcut.shortcutId,
            userSerial = shortcut.userSerial,
            parentEntry = parentEntry,
            sizePx = px,
            showParentBadge = true
        )

        gravity = if (showLabel) Gravity.CENTER_HORIZONTAL else Gravity.CENTER
        if (showLabel) {
            labelView.visibility = VISIBLE
            labelView.text = shortcut.label
            labelView.setTextColor(OrbitTheme.homeLabelColor(palette))
            labelView.setShadowLayer(4f, 0f, 1.5f, OrbitTheme.homeLabelShadowColor(palette))
        } else {
            labelView.visibility = GONE
        }

        updateBadgeCount(badgeCount, palette)
    }

    private fun applyIconFrameSizing(px: Int, innerPx: Int = px) {
        if (lastSizedPx == px && lastSizedInnerPx == innerPx) return
        lastSizedPx = px
        lastSizedInnerPx = innerPx
        iconView.layoutParams = (iconView.layoutParams as FrameLayout.LayoutParams).apply {
            width = innerPx
            height = innerPx
        }
        val frameSize = px + dp(8)
        iconFrame.layoutParams = (iconFrame.layoutParams as LayoutParams).apply {
            width = frameSize
            height = frameSize
        }
        mergeHighlight.layoutParams = (mergeHighlight.layoutParams as FrameLayout.LayoutParams).apply {
            width = frameSize
            height = frameSize
        }
        val ringSize = px + dp(10)
        mergeProgressRing.layoutParams = (mergeProgressRing.layoutParams as FrameLayout.LayoutParams).apply {
            width = ringSize
            height = ringSize
        }
        labelView.textSize = if (px <= dp(46)) 11f else 12f
    }

    fun updateBadgeCount(badgeCount: Int, palette: OrbitPalette) {
        if (badgeCount > 0) {
            badgeDotDrawable.setColor(palette.primary)
            badgeDotDrawable.setStroke(dp(1), palette.surface)
            badgeDot.visibility = VISIBLE
        } else {
            badgeDot.visibility = GONE
        }
    }

    fun setEditMode(
        enabled: Boolean,
        palette: OrbitPalette,
        selected: Boolean = false,
        onRemove: (() -> Unit)? = null
    ) {
        editMode = enabled
        batchSelected = enabled && selected
        onEditRemove = onRemove
        if (enabled) {
            updateEditBadgeVisual(palette)
            removeBadge.visibility = VISIBLE
            badgeDot.visibility = GONE
        } else {
            batchSelected = false
            removeBadge.visibility = GONE
            setMergeHighlight(false, palette)
        }
    }

    fun setBatchSelected(selected: Boolean, palette: OrbitPalette) {
        if (!editMode) return
        batchSelected = selected
        updateEditBadgeVisual(palette)
        val targetScale = if (selected) 0.94f else 1f
        SpringPhysics.animate(this, DynamicAnimation.SCALE_X, targetScale, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(this, DynamicAnimation.SCALE_Y, targetScale, stiffness = SpringForce.STIFFNESS_MEDIUM)
    }

    private fun updateEditBadgeVisual(palette: OrbitPalette) {
        if (batchSelected) {
            removeBadge.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
            removeBadgeDrawable.setColor(palette.primary)
            removeBadgeDrawable.setStroke(dp(1), palette.onPrimary)
            removeBadge.setColorFilter(palette.onPrimary)
        } else {
            removeBadge.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            removeBadgeDrawable.setColor(palette.primaryContainer)
            removeBadgeDrawable.setStroke(dp(1), palette.outlineVariant)
            removeBadge.setColorFilter(palette.onPrimaryContainer)
        }
    }

    fun setMergeHoldProgress(progress: Float, palette: OrbitPalette) {
        val clamped = progress.coerceIn(0f, 1f)
        if (clamped <= 0f) {
            mergeProgressRing.setProgress(0f, palette)
            mergeProgressRing.visibility = GONE
            return
        }
        mergeProgressRing.visibility = VISIBLE
        mergeProgressRing.setProgress(clamped, palette)
    }

    fun setMergeHighlight(active: Boolean, palette: OrbitPalette) {
        if (active) {
            mergeProgressRing.visibility = VISIBLE
            mergeProgressRing.setProgress(1f, palette)
            mergeHighlightDrawable.apply {
                cornerRadius = dp(24).toFloat()
                setColor((0x38 shl 24) or (palette.primaryContainer and 0x00FFFFFF))
                setStroke(dp(2), palette.primary)
            }
            mergeHighlight.visibility = VISIBLE
            SpringPhysics.animate(
                mergeHighlight,
                DynamicAnimation.SCALE_X,
                1.18f,
                dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(
                mergeHighlight,
                DynamicAnimation.SCALE_Y,
                1.18f,
                dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(
                this,
                DynamicAnimation.SCALE_X,
                1.12f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(
                this,
                DynamicAnimation.SCALE_Y,
                1.12f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
        } else {
            mergeProgressRing.setProgress(0f, palette)
            mergeProgressRing.visibility = GONE
            mergeHighlight.visibility = GONE
            mergeHighlight.scaleX = 1f
            mergeHighlight.scaleY = 1f
            if (scaleX != 1f || scaleY != 1f) {
                SpringPhysics.animate(
                    this,
                    DynamicAnimation.SCALE_X,
                    if (batchSelected) 0.94f else 1f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = SpringForce.STIFFNESS_MEDIUM
                )
                SpringPhysics.animate(
                    this,
                    DynamicAnimation.SCALE_Y,
                    if (batchSelected) 0.94f else 1f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = SpringForce.STIFFNESS_MEDIUM
                )
            }
        }
    }

    fun isPointInRemoveBadge(localX: Float, localY: Float): Boolean {
        if (!editMode || removeBadge.visibility != VISIBLE) return false
        val frameLeft = iconFrame.left
        val frameTop = iconFrame.top
        val sl = dp(8).toFloat()
        return localX in (frameLeft + removeBadge.left - sl)..(frameLeft + removeBadge.right + sl) &&
            localY in (frameTop + removeBadge.top - sl)..(frameTop + removeBadge.bottom + sl)
    }

    fun exportDragBitmap(): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val badgeWasVisible = removeBadge.visibility
        removeBadge.visibility = INVISIBLE
        draw(c)
        removeBadge.visibility = badgeWasVisible
        return bmp
    }

    /**
     * Exports only the clean icon graphic (without label or edit badges) for rendering
     * inside the instant-snap silhouette landing indicator.
     */
    fun exportIconOnlyBitmap(): Bitmap? {
        val w = iconView.width
        val h = iconView.height
        if (w <= 0 || h <= 0) return exportDragBitmap()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        iconView.draw(c)
        return bmp
    }

    fun cancelPendingLongPress() {
        mainHandler.removeCallbacks(longPressRunnable)
        mainHandler.removeCallbacks(openArmedMenuRunnable)
        longPressArmed = false
        longPressFired = false
        pressed = false
        SpringPhysics.cancel(this, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(this, DynamicAnimation.SCALE_Y)
        scaleX = 1f
        scaleY = 1f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editMode) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                longPressArmed = false
                longPressFired = false
                swipeUpFired = false
                pressed = true
                SpringPhysics.pressDown(this)
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.removeCallbacks(openArmedMenuRunnable)
                val timeoutMs = if (enableLongPressDrag) 300L else ViewConfiguration.getLongPressTimeout().toLong()
                mainHandler.postDelayed(longPressRunnable, timeoutMs)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (!longPressArmed && (abs(dx) > touchSlop * 0.65f || abs(dy) > touchSlop * 0.65f)) {
                    mainHandler.removeCallbacks(longPressRunnable)
                }
                if (!longPressArmed && !swipeUpFired && !longPressFired && onSwipeUp != null &&
                    dy < -swipeTriggerPx && abs(dy) > abs(dx) * 1.3f
                ) {
                    swipeUpFired = true
                    pressed = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    SpringPhysics.releaseBounce(this)
                    OrbitUi.haptic(this, HapticPreset.GESTURE_START)
                    onSwipeUp?.invoke()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.removeCallbacks(openArmedMenuRunnable)
                if (longPressArmed) {
                    longPressArmed = false
                    longPressFired = true
                    pressed = false
                    SpringPhysics.releaseBounce(this)
                    if (useAnchoredPopupOnArm && onLongPressRelease != null) {
                        onLongPressRelease?.invoke()
                    } else {
                        onLongPress?.invoke()
                    }
                    return true
                }
                val wasPressed = pressed
                pressed = false
                SpringPhysics.releaseBounce(this)
                if (wasPressed && !longPressFired && !swipeUpFired) {
                    onClick?.invoke()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.removeCallbacks(openArmedMenuRunnable)
                longPressArmed = false
                pressed = false
                SpringPhysics.releaseBounce(this)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(longPressRunnable)
        mainHandler.removeCallbacks(openArmedMenuRunnable)
        super.onDetachedFromWindow()
    }


    private class MergeProgressRingView(context: Context) : View(context) {
        private var progress: Float = 0f
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.6f * resources.displayMetrics.density
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.0f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
        }
        private val arcRect = RectF()

        fun setProgress(value: Float, palette: OrbitPalette) {
            progress = value.coerceIn(0f, 1f)
            trackPaint.color = (0x30 shl 24) or (palette.primary and 0x00FFFFFF)
            arcPaint.color = palette.primary
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (progress <= 0f) return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f || h <= 4f) return
            val inset = arcPaint.strokeWidth * 0.65f
            arcRect.set(inset, inset, w - inset, h - inset)
            canvas.drawOval(arcRect, trackPaint)
            canvas.drawArc(arcRect, -90f, 360f * progress, false, arcPaint)
        }
    }

    companion object {
        private val SHARED_MAIN_HANDLER = Handler(Looper.getMainLooper())
        private val MEDIUM_TYPEFACE: android.graphics.Typeface by lazy {
            android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
    }
}
