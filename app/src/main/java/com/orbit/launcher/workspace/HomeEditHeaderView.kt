package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

/**
 * Floating edit-mode card header bar and card frame border styling for [HomeCockpitView].
 */
internal class HomeEditHeaderView(
    context: Context,
    private val cardFrame: FrameLayout,
    private val unifiedGrid: View,
    private val isPrimaryPage: () -> Boolean,
    private val onSetMainPageClick: () -> Unit,
    private val onUndoClick: () -> Unit,
    private val onRedoClick: () -> Unit,
    private val onDeletePageClick: () -> Unit,
    private val onExitEditMode: () -> Unit
) : LinearLayout(context) {

    private val cardMainPill = TextView(context)
    private val editModeLabel = TextView(context)
    private val cardPageBadge = TextView(context)
    private val editUndoBtn = TextView(context)
    private val editRedoBtn = TextView(context)
    private val cardDeleteBtn = ImageView(context)
    private val editDoneBtn = TextView(context)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, 0)
        elevation = context.dp(14).toFloat()
        visibility = GONE

        cardMainPill.apply {
            textSize = 12f
            maxLines = 1
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(12), 0, context.dp(12), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!isPrimaryPage()) {
                    OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                    onSetMainPageClick()
                }
            }
        }
        editModeLabel.apply {
            text = DEFAULT_EDIT_HINT
            textSize = 12f
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(12), 0, context.dp(12), 0)
            visibility = GONE
        }
        cardPageBadge.apply {
            textSize = 11.5f
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(context.dp(10), 0, context.dp(10), 0)
        }
        editUndoBtn.apply {
            text = context.getString(R.string.ws_undo)
            textSize = 11.5f
            gravity = Gravity.CENTER
            visibility = GONE
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(10), 0, context.dp(10), 0)
            setOnClickListener { onUndoClick() }
        }
        editRedoBtn.apply {
            text = context.getString(R.string.ws_redo)
            textSize = 11.5f
            gravity = Gravity.CENTER
            visibility = GONE
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(10), 0, context.dp(10), 0)
            setOnClickListener { onRedoClick() }
        }
        cardDeleteBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_delete))
            contentDescription = context.getString(R.string.ws_delete_screen)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(context.dp(7), context.dp(7), context.dp(7), context.dp(7))
            isClickable = true
            isFocusable = true
            visibility = GONE
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                onDeletePageClick()
            }
        }
        editDoneBtn.apply {
            text = context.getString(R.string.ws_done)
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(14), 0, context.dp(14), 0)
            setOnClickListener { onExitEditMode() }
        }

        val pillH = context.dp(32)
        addView(cardMainPill, LayoutParams(LayoutParams.WRAP_CONTENT, pillH))
        addView(editModeLabel, LayoutParams(LayoutParams.WRAP_CONTENT, pillH))
        addView(View(context), LayoutParams(0, 1, 1f))
        addView(cardPageBadge, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(28)))
        addView(View(context), LayoutParams(0, 1, 1f))
        addView(editUndoBtn, LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply { marginEnd = context.dp(6) })
        addView(editRedoBtn, LayoutParams(LayoutParams.WRAP_CONTENT, pillH).apply { marginEnd = context.dp(6) })
        addView(cardDeleteBtn, LayoutParams(pillH, pillH).apply { marginEnd = context.dp(6) })
        addView(editDoneBtn, LayoutParams(LayoutParams.WRAP_CONTENT, pillH))
    }

    fun refreshChrome(
        editMode: Boolean,
        editCardFocused: Boolean,
        inWidgetPlacement: Boolean,
        pageIndex: Int,
        totalPages: Int,
        canUndo: Boolean,
        canRedo: Boolean,
        statusText: String?,
        palette: OrbitPalette
    ) {
        val primary = isPrimaryPage()
        visibility = if (editMode && editCardFocused) VISIBLE else GONE
        cardMainPill.text = if (primary) "★ Main" else "☆ Set Main"
        cardPageBadge.text = "${pageIndex + 1} / $totalPages"
        val hasStatus = !statusText.isNullOrBlank()
        cardMainPill.visibility = if (hasStatus) GONE else VISIBLE
        editModeLabel.visibility = if (hasStatus) VISIBLE else GONE
        if (hasStatus) editModeLabel.text = statusText
        val showUndo = editMode && canUndo && !hasStatus
        val showRedo = editMode && canRedo && !hasStatus
        editUndoBtn.visibility = if (showUndo) VISIBLE else GONE
        editRedoBtn.visibility = if (showRedo) VISIBLE else GONE
        cardPageBadge.visibility = if (!hasStatus && !(showUndo && showRedo)) VISIBLE else GONE
        cardDeleteBtn.visibility = if (!hasStatus && !primary && totalPages > 1) VISIBLE else GONE
        applyCardFrameVisual(editMode, editCardFocused, inWidgetPlacement, palette)
    }

    fun updateStatusTextOnly(
        editMode: Boolean,
        canUndo: Boolean,
        canRedo: Boolean,
        totalPages: Int,
        statusText: String?
    ) {
        val primary = isPrimaryPage()
        val hasStatus = !statusText.isNullOrBlank()
        cardMainPill.visibility = if (hasStatus) GONE else VISIBLE
        editModeLabel.visibility = if (hasStatus) VISIBLE else GONE
        if (hasStatus && editModeLabel.text != statusText) editModeLabel.text = statusText
        val showUndo = editMode && canUndo && !hasStatus
        val showRedo = editMode && canRedo && !hasStatus
        editUndoBtn.visibility = if (showUndo) VISIBLE else GONE
        editRedoBtn.visibility = if (showRedo) VISIBLE else GONE
        cardPageBadge.visibility = if (!hasStatus && !(showUndo && showRedo)) VISIBLE else GONE
        cardDeleteBtn.visibility = if (!hasStatus && !primary && totalPages > 1) VISIBLE else GONE
    }

    fun applyPalette(
        palette: OrbitPalette,
        editMode: Boolean,
        editCardFocused: Boolean,
        inWidgetPlacement: Boolean
    ) {
        val pillAlpha = if (palette.isNightMode) 0xCC else 0xE6
        val pillBg = (pillAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val pillStroke = (0x38 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
        background = null
        editModeLabel.background = GradientDrawable().apply {
            cornerRadius = context.dp(16).toFloat()
            setColor(pillBg)
            setStroke(context.dp(1), pillStroke)
        }
        editModeLabel.setTextColor(palette.onSurface)
        editUndoBtn.background = OrbitUi.rippleCard(pillBg, context.dp(16).toFloat(), palette, pillStroke, context.dp(1))
        editUndoBtn.setTextColor(palette.onSurface)
        editRedoBtn.background = OrbitUi.rippleCard(pillBg, context.dp(16).toFloat(), palette, pillStroke, context.dp(1))
        editRedoBtn.setTextColor(palette.onSurface)
        editDoneBtn.background = OrbitUi.rippleCard(palette.primary, context.dp(16).toFloat(), palette)
        editDoneBtn.setTextColor(palette.onPrimary)
        applyCardFrameVisual(editMode, editCardFocused, inWidgetPlacement, palette)
    }

    fun applyCardFrameVisual(
        editMode: Boolean,
        editCardFocused: Boolean,
        inWidgetPlacement: Boolean,
        palette: OrbitPalette
    ) {
        val primary = isPrimaryPage()
        val pillAlpha = if (palette.isNightMode) 0xCC else 0xE6
        val pillBg = (pillAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val pillStroke = (0x38 shl 24) or (palette.outlineVariant and 0x00FFFFFF)

        cardMainPill.background = if (primary) {
            GradientDrawable().apply {
                cornerRadius = context.dp(16).toFloat()
                setColor(palette.primaryContainer)
            }
        } else {
            OrbitUi.rippleCard(pillBg, context.dp(16).toFloat(), palette, pillStroke, context.dp(1))
        }
        cardMainPill.setTextColor(if (primary) palette.onPrimaryContainer else palette.onSurface)

        cardPageBadge.background = GradientDrawable().apply {
            cornerRadius = context.dp(14).toFloat()
            setColor(pillBg)
            setStroke(context.dp(1), pillStroke)
        }
        cardPageBadge.setTextColor(palette.onSurfaceVariant)

        val deleteBg = (0xCC shl 24) or (palette.errorContainer and 0x00FFFFFF)
        cardDeleteBtn.background = OrbitUi.rippleCard(
            deleteBg, context.dp(16).toFloat(), palette,
            (0x40 shl 24) or (palette.onErrorContainer and 0x00FFFFFF), context.dp(1)
        )
        cardDeleteBtn.setColorFilter(palette.onErrorContainer)

        if (editMode && !inWidgetPlacement) {
            val cardAlpha = if (palette.isNightMode) 0x30 else 0x3C
            val strokeColor = if (editCardFocused) {
                (0x99 shl 24) or (palette.primary and 0x00FFFFFF)
            } else {
                (0x44 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
            }
            cardFrame.background = GradientDrawable().apply {
                cornerRadius = context.dp(28).toFloat()
                setColor((cardAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
                setStroke(if (editCardFocused) context.dp(2) else context.dp(1), strokeColor)
            }
            cardFrame.elevation = context.dp(if (editCardFocused) 6 else 2).toFloat()
        } else {
            cardFrame.background = null
            cardFrame.elevation = 0f
        }
        unifiedGrid.background = null
    }

    private companion object {
        const val DEFAULT_EDIT_HINT = "Rearrange"
    }
}
