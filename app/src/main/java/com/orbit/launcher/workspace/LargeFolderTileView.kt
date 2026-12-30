package com.orbit.launcher.workspace

import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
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
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.WorkspaceItem
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * ColorOS 17 / One UI-inspired 2x2 Direct-Launch Large Folder card.
 * Displays 3 direct-launch app icons plus a 4th slot that either launches the 4th app directly
 * (when the folder has <= 4 apps) or renders a 2x2 mini-mosaic expander to open the full folder.
 */
class LargeFolderTileView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val cardRoot = LinearLayout(context)
    private val rowTop = LinearLayout(context)
    private val rowBottom = LinearLayout(context)
    private val smartEmptyBox = LinearLayout(context)
    private val smartEmptyIcon = ImageView(context)
    private val smartEmptyLabel = TextView(context)
    private val titleView = TextView(context)
    private val removeBadgeHitTarget = FrameLayout(context)
    private val removeBadge = TextView(context)

    private val directBadgeViews = ArrayList<Pair<String, TextView>>(4)
    private var overflowPackages: List<String> = emptyList()
    private var overflowBadgeView: TextView? = null
    private var overflowMosaicView: View? = null
    private var lastBadges: Map<String, Int> = emptyMap()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var longPressScheduled = false
    private var longPressArmed = false

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var editMode: Boolean = false

    var onDirectAppClick: ((AppEntry, View) -> Unit)? = null
    var onOpenFolderClick: ((View) -> Unit)? = null
    var onFolderLongPressArmed: ((rawX: Float, rawY: Float) -> Unit)? = null
    var onFolderLongPressRelease: (() -> Unit)? = null
    var onFolderDragAway: ((rawX: Float, rawY: Float, offsetX: Float, offsetY: Float) -> Boolean)? = null
    var onRemoveClick: (() -> Unit)? = null

    private val longPressRunnable = Runnable {
        if (!longPressScheduled) return@Runnable
        longPressScheduled = false
        longPressArmed = true
        OrbitUi.haptic(this, HapticFeedbackConstants.LONG_PRESS)
        onFolderLongPressArmed?.invoke(downX, downY)
    }

    init {
        clipChildren = false
        clipToPadding = false

        cardRoot.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(8))
        }
        rowTop.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        rowBottom.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        titleView.apply {
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), dp(2), dp(4), 0)
            setOnClickListener { onOpenFolderClick?.invoke(this@LargeFolderTileView) }
        }

        cardRoot.addView(rowTop, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        cardRoot.addView(rowBottom, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        smartEmptyBox.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = GONE
            setOnClickListener { onOpenFolderClick?.invoke(this@LargeFolderTileView) }
            smartEmptyIcon.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
            smartEmptyLabel.apply {
                textSize = 12.5f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(4), dp(6), dp(4), 0)
            }
            addView(smartEmptyIcon, LinearLayout.LayoutParams(dp(34), dp(34)))
            addView(smartEmptyLabel, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        cardRoot.addView(smartEmptyBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        cardRoot.addView(titleView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        addView(cardRoot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        removeBadgeHitTarget.apply {
            visibility = GONE
            elevation = dp(8).toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.ws_remove_folder)
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                onRemoveClick?.invoke()
            }
        }
        removeBadge.apply {
            text = "×"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        removeBadgeHitTarget.addView(
            removeBadge,
            LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(4)
                marginEnd = dp(4)
            }
        )
        addView(
            removeBadgeHitTarget,
            LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END)
        )
    }

    fun bind(
        folder: WorkspaceItem.Folder,
        catalog: AppCatalog,
        pipeline: IconPipeline,
        palette: OrbitPalette,
        showLabel: Boolean,
        overrideEntries: List<AppEntry>? = null,
        smartEmptyText: String? = null,
        badges: Map<String, Int> = emptyMap(),
        focusMode: FocusMode = FocusMode.ALL,
        mindfulPackages: Set<String> = emptySet()
    ) {
        lastBadges = badges
        applyPalette(palette)
        titleView.text = folder.title
        titleView.visibility = if (showLabel) VISIBLE else GONE

        val entries = overrideEntries ?: folder.apps.mapNotNull { catalog.find(it) }
        rowTop.removeAllViews()
        rowBottom.removeAllViews()
        directBadgeViews.clear()
        overflowPackages = emptyList()
        overflowBadgeView = null
        overflowMosaicView = null

        if (entries.isEmpty() && folder.isSmartFolder && !smartEmptyText.isNullOrBlank()) {
            rowTop.visibility = GONE
            rowBottom.visibility = GONE
            smartEmptyBox.visibility = VISIBLE
            smartEmptyLabel.text = smartEmptyText
            return
        }

        smartEmptyBox.visibility = GONE
        rowTop.visibility = VISIBLE
        rowBottom.visibility = VISIBLE

        val hasOverflow = entries.size > 4
        val directCount = if (hasOverflow) 3 else entries.size.coerceAtMost(4)

        for (slot in 0 until 4) {
            val row = if (slot < 2) rowTop else rowBottom
            val cell: View = when {
                slot < directCount -> {
                    val entry = entries[slot]
                    buildDirectAppCell(entry, pipeline, badges, focusMode, mindfulPackages)
                }
                slot == 3 && hasOverflow -> {
                    val tailEntries = entries.drop(3)
                    overflowPackages = tailEntries.map { it.key.packageName }.distinct()
                    buildMiniMosaicCell(tailEntries, pipeline, badges, focusMode, mindfulPackages).also {
                        overflowMosaicView = it
                    }
                }
                else -> {
                    View(context).apply {
                        setOnClickListener { onOpenFolderClick?.invoke(this@LargeFolderTileView) }
                    }
                }
            }
            row.addView(
                cell,
                LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
            )
        }
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val bgAlpha = if (palette.isNightMode) 0xAA else 0xC8
        cardRoot.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor((bgAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(dp(1), (0x48 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        titleView.setTextColor(palette.onSurface)
        smartEmptyIcon.setColorFilter(palette.primary)
        smartEmptyLabel.setTextColor(palette.onSurface)

        removeBadge.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.errorContainer)
        }
        removeBadge.setTextColor(palette.onErrorContainer)

        overflowMosaicView?.background = OrbitUi.rippleCard(
            fillColor = (0x55 shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF),
            radiusPx = dp(16).toFloat(),
            palette = palette
        )
        updateBadges(lastBadges, palette)
    }

    fun updateBadges(badges: Map<String, Int>, palette: OrbitPalette = this.palette) {
        lastBadges = badges
        this.palette = palette
        for ((pkg, badgeView) in directBadgeViews) {
            styleMiniBadge(badgeView, if (editMode) 0 else (badges[pkg] ?: 0), palette)
        }
        overflowBadgeView?.let { badgeView ->
            val count = if (editMode) 0 else overflowPackages.sumOf { badges[it] ?: 0 }
            styleMiniBadge(badgeView, count, palette)
        }
    }

    private fun styleMiniBadge(badgeView: TextView, count: Int, palette: OrbitPalette) {
        if (count <= 0) {
            badgeView.visibility = GONE
            return
        }
        badgeView.visibility = VISIBLE
        badgeView.text = if (count > 99) "99+" else count.toString()
        badgeView.setTextColor(palette.onPrimary)
        val bg = (badgeView.background as? GradientDrawable) ?: GradientDrawable().also {
            it.cornerRadius = dp(8).toFloat()
            badgeView.background = it
        }
        bg.setColor(palette.primary)
        bg.setStroke(dp(1), palette.surface)
    }

    private fun createMiniBadgeView(): TextView = TextView(context).apply {
        textSize = 9.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        includeFontPadding = false
        minWidth = dp(16)
        setPadding(dp(4), dp(1), dp(4), dp(1))
        visibility = GONE
    }

    private fun buildDirectAppCell(
        entry: AppEntry,
        pipeline: IconPipeline,
        badges: Map<String, Int>,
        focusMode: FocusMode,
        mindfulPackages: Set<String>
    ): FrameLayout {
        val dimmed = FocusModeFilter.shouldDimApp(
            pkg = entry.key.packageName,
            isWorkProfile = entry.profile == ProfileKind.WORK,
            focusMode = focusMode,
            mindfulPackages = mindfulPackages
        )
        val box = FrameLayout(context).apply {
            contentDescription = entry.label
            alpha = if (dimmed) 0.52f else 1f
            background = OrbitUi.rippleCard(
                fillColor = 0x00000000,
                radiusPx = dp(16).toFloat(),
                palette = palette
            )
            setOnClickListener {
                if (!editMode) {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    onDirectAppClick?.invoke(entry, this)
                } else {
                    onOpenFolderClick?.invoke(this@LargeFolderTileView)
                }
            }
        }
        val iv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            pipeline.bind(this, entry, dp(46))
        }
        box.addView(iv, LayoutParams(dp(46), dp(46), Gravity.CENTER))

        val badge = createMiniBadgeView()
        styleMiniBadge(badge, if (editMode) 0 else (badges[entry.key.packageName] ?: 0), palette)
        directBadgeViews += (entry.key.packageName to badge)
        box.addView(
            badge,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(16), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(2)
                marginEnd = dp(2)
            }
        )
        return box
    }

    private fun buildMiniMosaicCell(
        overflowEntries: List<AppEntry>,
        pipeline: IconPipeline,
        badges: Map<String, Int>,
        focusMode: FocusMode,
        mindfulPackages: Set<String>
    ): FrameLayout {
        val wrapper = FrameLayout(context).apply {
            contentDescription = context.getString(R.string.ws_open_folder)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = OrbitUi.rippleCard(
                fillColor = (0x55 shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF),
                radiusPx = dp(16).toFloat(),
                palette = palette
            )
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                onOpenFolderClick?.invoke(this@LargeFolderTileView)
            }
        }
        val mosaic = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = false
            isFocusable = false
        }
        for (r in 0 until 2) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (c in 0 until 2) {
                val idx = r * 2 + c
                val entry = overflowEntries.getOrNull(idx)
                val mini = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    if (entry != null) {
                        val dimmed = FocusModeFilter.shouldDimApp(
                            pkg = entry.key.packageName,
                            isWorkProfile = entry.profile == ProfileKind.WORK,
                            focusMode = focusMode,
                            mindfulPackages = mindfulPackages
                        )
                        alpha = if (dimmed) 0.52f else 1f
                        pipeline.bind(this, entry, dp(18))
                    }
                }
                row.addView(
                    mini,
                    LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                        setMargins(dp(2), dp(2), dp(2), dp(2))
                    }
                )
            }
            mosaic.addView(row)
        }
        wrapper.addView(mosaic, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val overflowBadge = createMiniBadgeView()
        val overflowCount = if (editMode) 0 else overflowPackages.sumOf { badges[it] ?: 0 }
        styleMiniBadge(overflowBadge, overflowCount, palette)
        overflowBadgeView = overflowBadge
        wrapper.addView(
            overflowBadge,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(16), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(1)
                marginEnd = dp(1)
            }
        )
        return wrapper
    }

    fun setEditMode(active: Boolean) {
        editMode = active
        removeBadgeHitTarget.visibility = if (active) VISIBLE else GONE
        updateBadges(lastBadges, palette)
    }

    fun cancelPendingLongPress() {
        longPressScheduled = false
        longPressArmed = false
        mainHandler.removeCallbacks(longPressRunnable)
    }

    fun exportDragBitmap(): Bitmap? {
        val w = width.takeIf { it > 0 } ?: return null
        val h = height.takeIf { it > 0 } ?: return null
        return runCatching {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            draw(Canvas(bmp))
            bmp
        }.getOrNull()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                longPressArmed = false
                longPressScheduled = true
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.postDelayed(longPressRunnable, 300L)
            }
            MotionEvent.ACTION_MOVE -> {
                if (longPressArmed) {
                    if (abs(ev.rawX - downX) > touchSlop * 0.45f || abs(ev.rawY - downY) > touchSlop * 0.45f) {
                        longPressArmed = false
                        val loc = IntArray(2)
                        getLocationInWindow(loc)
                        val offX = (downX - loc[0]).coerceIn(0f, width.toFloat())
                        val offY = (downY - loc[1]).coerceIn(0f, height.toFloat())
                        if (onFolderDragAway?.invoke(ev.rawX, ev.rawY, offX, offY) == true) {
                            val cancel = MotionEvent.obtain(ev)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            return true
                        }
                    }
                    return true
                }
                if (longPressScheduled && (abs(ev.rawX - downX) > touchSlop * 0.6f || abs(ev.rawY - downY) > touchSlop * 0.6f)) {
                    cancelPendingLongPress()
                }
            }
            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPressRunnable)
                longPressScheduled = false
                if (longPressArmed) {
                    longPressArmed = false
                    onFolderLongPressRelease?.invoke()
                    val cancel = MotionEvent.obtain(ev)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                cancelPendingLongPress()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDetachedFromWindow() {
        cancelPendingLongPress()
        super.onDetachedFromWindow()
    }

}
