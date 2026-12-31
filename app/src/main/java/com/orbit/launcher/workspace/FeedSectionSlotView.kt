package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.FeedSectionId
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

/**
 * Reorderable wrapper around a single Cockpit Feed section card.
 * Keeps [contentView] alive across drags, arrow moves, and edit-mode toggles so
 * hosted widgets never lose state or re-inflate unnecessarily.
 */
internal class FeedSectionSlotView(
    context: Context,
    val sectionId: FeedSectionId,
    val contentView: View,
    private val isDynamicHidden: () -> Boolean = { false }
) : LinearLayout(context) {

    private val editBar = LinearLayout(context)
    val dragHandle = ImageView(context)
    private val titleLabel = TextView(context)
    val moveUpBtn = ImageView(context)
    val moveDownBtn = ImageView(context)

    var onMoveUp: (() -> Unit)? = null
    var onMoveDown: (() -> Unit)? = null

    init {
        orientation = VERTICAL

        editBar.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(4), context.dp(2), context.dp(4), context.dp(2))
            visibility = GONE
        }

        dragHandle.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_reorder))
            setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            contentDescription = context.getString(R.string.ws_drag_section_handle)
            isClickable = true
            isFocusable = true
        }

        titleLabel.apply {
            text = sectionId.displayName
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(4), 0, context.dp(4), 0)
        }

        moveUpBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_up))
            setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            contentDescription = context.getString(R.string.ws_move_section_up)
            setOnClickListener { onMoveUp?.invoke() }
        }

        moveDownBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_up))
            rotation = 180f
            setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            contentDescription = context.getString(R.string.ws_move_section_down)
            setOnClickListener { onMoveDown?.invoke() }
        }

        editBar.addView(dragHandle, LayoutParams(context.dp(44), context.dp(44)))
        editBar.addView(titleLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        editBar.addView(moveUpBtn, LayoutParams(context.dp(44), context.dp(44)))
        editBar.addView(moveDownBtn, LayoutParams(context.dp(44), context.dp(44)))

        addView(editBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(contentView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun applyPalette(palette: OrbitPalette, editing: Boolean) {
        if (editing) {
            val fill = (0x24 shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF)
            val stroke = (0x88 shl 24) or (palette.primary and 0x00FFFFFF)
            background = GradientDrawable().apply {
                cornerRadius = context.dp(26).toFloat()
                setColor(fill)
                setStroke(context.dp(1), stroke, context.dp(6).toFloat(), context.dp(4).toFloat())
            }
            setPadding(context.dp(4), context.dp(2), context.dp(4), context.dp(4))
        } else {
            background = null
            setPadding(0, 0, 0, 0)
        }
        dragHandle.setColorFilter(palette.primary)
        dragHandle.background = OrbitUi.rippleCard(0x00000000, context.dp(22).toFloat(), palette)
        titleLabel.setTextColor(palette.primary)
        moveUpBtn.setColorFilter(palette.onSurface)
        moveUpBtn.background = OrbitUi.rippleCard(0x00000000, context.dp(22).toFloat(), palette)
        moveDownBtn.setColorFilter(palette.onSurface)
        moveDownBtn.background = OrbitUi.rippleCard(0x00000000, context.dp(22).toFloat(), palette)
    }

    fun setEditState(editing: Boolean, index: Int, total: Int, palette: OrbitPalette) {
        editBar.visibility = if (editing) VISIBLE else GONE
        val suffix = if (editing && isDynamicHidden()) {
            " • ${context.getString(R.string.ws_shown_when_active)}"
        } else {
            ""
        }
        titleLabel.text = "${sectionId.displayName}$suffix"
        val canMoveUp = index > 0
        val canMoveDown = index < total - 1
        moveUpBtn.isEnabled = canMoveUp
        moveUpBtn.alpha = if (canMoveUp) 1f else 0.3f
        moveDownBtn.isEnabled = canMoveDown
        moveDownBtn.alpha = if (canMoveDown) 1f else 0.3f
        applyPalette(palette, editing)
        syncVisibility(editing)
    }

    fun syncVisibility(editing: Boolean) {
        visibility = if (editing || !isDynamicHidden()) VISIBLE else GONE
    }
}
