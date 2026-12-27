package com.orbit.launcher

import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import kotlin.math.roundToInt

/**
 * Pure JVM-testable bounded Undo/Redo history stack for Home screen edit mode sessions.
 * Keeps `pop()` backwards compatible while adding full `undo(current)` / `redo(current)`.
 */
internal class EditModeUndoStack(
    private val maxSnapshots: Int = DEFAULT_MAX_SNAPSHOTS
) {
    private val undoDeque = ArrayDeque<OrbitLayout>()
    private val redoDeque = ArrayDeque<OrbitLayout>()

    val canUndo: Boolean get() = undoDeque.isNotEmpty()
    val canRedo: Boolean get() = redoDeque.isNotEmpty()
    val size: Int get() = undoDeque.size
    val redoSize: Int get() = redoDeque.size

    fun push(snapshot: OrbitLayout) {
        if (maxSnapshots <= 0) return
        redoDeque.clear()
        undoDeque.addLast(snapshot)
        while (undoDeque.size > maxSnapshots) {
            undoDeque.removeFirst()
        }
    }

    fun pop(): OrbitLayout? = undoDeque.removeLastOrNull()

    fun undo(current: OrbitLayout): OrbitLayout? {
        val prev = undoDeque.removeLastOrNull() ?: return null
        redoDeque.addLast(current)
        while (redoDeque.size > maxSnapshots) {
            redoDeque.removeFirst()
        }
        return prev
    }

    fun redo(current: OrbitLayout): OrbitLayout? {
        val next = redoDeque.removeLastOrNull() ?: return null
        undoDeque.addLast(current)
        while (undoDeque.size > maxSnapshots) {
            undoDeque.removeFirst()
        }
        return next
    }

    fun clear() {
        undoDeque.clear()
        redoDeque.clear()
    }

    companion object {
        const val DEFAULT_MAX_SNAPSHOTS = 20
    }
}

/**
 * Floating bottom action bar shown in place of the Dock during idle Home edit mode.
 * Morphs into a Multi-Select Batch Action bar when 1+ icons are selected, and yields cleanly
 * to the live Dock whenever a single-item drag is underway so Home-to-Dock dropping always works.
 */
internal class EditModeBottomBar(
    private val context: Context,
    private val onAddApps: () -> Unit,
    private val onAddWidgets: () -> Unit,
    private val onManagePages: () -> Unit,
    private val onWallpaperAndStyle: () -> Unit,
    private val onBatchGroupFolder: () -> Unit = {},
    private val onBatchMove: () -> Unit = {},
    private val onBatchRemove: () -> Unit = {},
    private val onBatchClear: () -> Unit = {}
) {
    private val normalRow = LinearLayout(context)
    private val batchRow = LinearLayout(context)
    private val actionViews = ArrayList<Triple<LinearLayout, ImageView, TextView>>(4)
    private val batchViews = ArrayList<Triple<LinearLayout, ImageView, TextView>>(4)
    private var batchGroupBtn: LinearLayout? = null
    private var batchRemoveLabel: TextView? = null
    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var batchCount: Int = 0

    val view: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        visibility = View.GONE
    }

    init {
        normalRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        batchRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }

        val normalActions = listOf(
            Triple(R.drawable.ic_apps, "Apps", onAddApps),
            Triple(R.drawable.ic_widgets, "Widgets", onAddWidgets),
            Triple(R.drawable.ic_reorder, "Pages", onManagePages),
            Triple(R.drawable.ic_wallpaper, "Style", onWallpaperAndStyle)
        )
        normalActions.forEach { (iconRes, title, onClick) ->
            val triple = createBarItem(iconRes, title, onClick)
            normalRow.addView(triple.first, itemLp())
            actionViews += triple
        }

        val batchSpecs = listOf(
            Triple(R.drawable.ic_folder, "Folder", onBatchGroupFolder),
            Triple(R.drawable.ic_apps, "Move", onBatchMove),
            Triple(R.drawable.ic_delete, "Remove", onBatchRemove),
            Triple(R.drawable.ic_close, "Clear", onBatchClear)
        )
        batchSpecs.forEachIndexed { idx, (iconRes, title, onClick) ->
            val triple = createBarItem(iconRes, title, onClick)
            if (idx == 0) batchGroupBtn = triple.first
            if (idx == 2) batchRemoveLabel = triple.third
            batchRow.addView(triple.first, itemLp())
            batchViews += triple
        }

        view.addView(normalRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.addView(batchRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        applyPalette(palette)
    }

    private fun createBarItem(
        iconRes: Int,
        title: String,
        onClick: () -> Unit
    ): Triple<LinearLayout, ImageView, TextView> {
        val btn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minimumHeight = context.dp(52)
            setPadding(context.dp(4), context.dp(8), context.dp(4), context.dp(8))
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
        }
        val label = TextView(context).apply {
            text = title
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        btn.addView(icon, LinearLayout.LayoutParams(context.dp(20), context.dp(20)))
        btn.addView(
            label,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(4)
            }
        )
        return Triple(btn, icon, label)
    }

    private fun itemLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(3)
            marginEnd = context.dp(3)
        }

    fun setBatchSelectionCount(count: Int) {
        batchCount = count.coerceAtLeast(0)
        if (batchCount > 0) {
            normalRow.visibility = View.GONE
            batchRow.visibility = View.VISIBLE
            batchRemoveLabel?.text = "Remove ($batchCount)"
            batchGroupBtn?.isEnabled = batchCount >= 2
            batchGroupBtn?.alpha = if (batchCount >= 2) 1f else 0.42f
        } else {
            batchRow.visibility = View.GONE
            normalRow.visibility = View.VISIBLE
        }
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val dockAlpha = if (palette.isNightMode) 0xCC else 0xE2
        view.background = GradientDrawable().apply {
            cornerRadius = context.dp(26).toFloat()
            setColor((dockAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(context.dp(1), (0x28 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        actionViews.forEachIndexed { idx, (btn, icon, label) ->
            val tint = if (idx == 0) palette.primary else palette.onSurface
            val cardColor = (0x1A shl 24) or (tint and 0x00FFFFFF)
            btn.background = OrbitUi.rippleCard(cardColor, context.dp(18).toFloat(), palette)
            icon.setColorFilter(tint)
            label.setTextColor(palette.onSurface)
        }
        batchViews.forEachIndexed { idx, (btn, icon, label) ->
            val tint = when (idx) {
                0, 1 -> palette.primary
                2 -> palette.onErrorContainer
                else -> palette.onSurface
            }
            val cardColor = when (idx) {
                2 -> palette.errorContainer
                else -> (0x1A shl 24) or (tint and 0x00FFFFFF)
            }
            btn.background = OrbitUi.rippleCard(cardColor, context.dp(18).toFloat(), palette)
            icon.setColorFilter(tint)
            label.setTextColor(if (idx == 2) palette.onErrorContainer else palette.onSurface)
        }
    }

    fun syncChromeVisibility(
        placingWidget: Boolean,
        inEditMode: Boolean,
        dockView: View,
        pageIndicatorView: View,
        activeDragAllowsDock: Boolean = false,
        tapToMoveActive: Boolean = false,
        showPageIndicator: Boolean = true
    ) {
        val indicatorVis = if (showPageIndicator) View.VISIBLE else View.GONE
        when {
            placingWidget || tapToMoveActive -> {
                dockView.visibility = View.GONE
                view.visibility = View.GONE
                pageIndicatorView.visibility = View.GONE
            }
            activeDragAllowsDock -> {
                dockView.visibility = View.VISIBLE
                view.visibility = View.GONE
                pageIndicatorView.visibility = indicatorVis
            }
            inEditMode -> {
                dockView.visibility = View.GONE
                view.visibility = View.VISIBLE
                pageIndicatorView.visibility = indicatorVis
            }
            else -> {
                dockView.visibility = View.VISIBLE
                view.visibility = View.GONE
                pageIndicatorView.visibility = indicatorVis
            }
        }
    }

}
