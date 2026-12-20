package com.orbit.launcher.workspace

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
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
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
    private val removeBadge = TextView(context)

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

        removeBadge.apply {
            text = "×"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            visibility = GONE
            elevation = dp(8).toFloat()
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                onRemoveClick?.invoke()
            }
        }
        addView(
            removeBadge,
            LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(4)
                marginEnd = dp(4)
            }
        )
    }

    fun bind(
        folder: WorkspaceItem.Folder,
        catalog: AppCatalog,
        pipeline: IconPipeline,
        palette: OrbitPalette,
        showLabel: Boolean,
        overrideEntries: List<AppEntry>? = null,
        smartEmptyText: String? = null
    ) {
        this.palette = palette
        val bgAlpha = if (palette.isNightMode) 0xAA else 0xC8
        cardRoot.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor((bgAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(dp(1), (0x48 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        titleView.text = folder.title
        titleView.setTextColor(palette.onSurface)
        titleView.visibility = if (showLabel) VISIBLE else GONE

        removeBadge.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.errorContainer)
        }
        removeBadge.setTextColor(palette.onErrorContainer)

        val entries = overrideEntries ?: folder.apps.mapNotNull { catalog.find(it) }
        rowTop.removeAllViews()
        rowBottom.removeAllViews()

        if (entries.isEmpty() && folder.isSmartFolder && !smartEmptyText.isNullOrBlank()) {
            rowTop.visibility = GONE
            rowBottom.visibility = GONE
            smartEmptyBox.visibility = VISIBLE
            smartEmptyIcon.setColorFilter(palette.primary)
            smartEmptyLabel.text = smartEmptyText
            smartEmptyLabel.setTextColor(palette.onSurface)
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
                    buildDirectAppCell(entry, pipeline)
                }
                slot == 3 && hasOverflow -> {
                    buildMiniMosaicCell(entries.drop(3).take(4), pipeline)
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

    private fun buildDirectAppCell(entry: AppEntry, pipeline: IconPipeline): FrameLayout {
        val box = FrameLayout(context).apply {
            contentDescription = entry.label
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
        return box
    }

    private fun buildMiniMosaicCell(overflowEntries: List<AppEntry>, pipeline: IconPipeline): LinearLayout {
        val mosaic = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            contentDescription = "Open folder"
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
                    if (entry != null) pipeline.bind(this, entry, dp(18))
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
        return mosaic
    }

    fun setEditMode(active: Boolean) {
        editMode = active
        removeBadge.visibility = if (active) VISIBLE else GONE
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
