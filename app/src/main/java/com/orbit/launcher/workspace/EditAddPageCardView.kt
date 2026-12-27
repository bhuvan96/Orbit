package com.orbit.launcher.workspace

import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import kotlin.math.roundToInt

/**
 * Trailing "+ New Screen" ghost card appended to the Edit Mode peeking screen carousel.
 * Matches the exact geometry and corner radius of active Home screen cards.
 */
internal class EditAddPageCardView(context: Context) : FrameLayout(context) {

    private val cardContainer = LinearLayout(context)
    private val iconBadge = ImageView(context)
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var bottomReservedPx: Int = 0
    private var editBottomReservedPx: Int = 0

    var onAddPageClick: (() -> Unit)? = null

    init {
        clipChildren = false
        clipToPadding = false

        cardContainer.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                onAddPageClick?.invoke()
            }
        }

        iconBadge.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_add))
            setPadding(dp(16), dp(16), dp(16), dp(16))
            contentDescription = context.getString(R.string.ws_add_new_home_screen)
        }
        titleView.apply {
            text = context.getString(R.string.ws_add_screen)
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        subtitleView.apply {
            text = context.getString(R.string.ws_tap_to_append_a_new_home_page)
            textSize = 12.5f
            gravity = Gravity.CENTER
        }

        cardContainer.addView(iconBadge, LinearLayout.LayoutParams(dp(58), dp(58)))
        cardContainer.addView(
            titleView,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            }
        )
        cardContainer.addView(
            subtitleView,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        )

        addView(cardContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        applyPalette(palette)
    }

    fun applyCardInsets(
        topInset: Int,
        bottomReserved: Int,
        bottomInset: Int = 0,
        editBottomReserved: Int = 0
    ) {
        if (topInsetPx == topInset &&
            bottomReservedPx == bottomReserved &&
            bottomInsetPx == bottomInset &&
            editBottomReservedPx == editBottomReserved
        ) {
            return
        }
        topInsetPx = topInset
        bottomInsetPx = bottomInset
        bottomReservedPx = bottomReserved
        editBottomReservedPx = editBottomReserved
        val lp = cardContainer.layoutParams as LayoutParams
        lp.topMargin = topInset + dp(52)
        lp.bottomMargin = when {
            editBottomReserved > 0 -> editBottomReserved
            bottomInset > 0 -> bottomInset + dp(152)
            else -> (bottomReserved - dp(36)).coerceAtLeast(dp(152))
        }
        lp.marginStart = dp(4)
        lp.marginEnd = dp(4)
        cardContainer.layoutParams = lp
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val bgAlpha = if (palette.isNightMode) 0x26 else 0x34
        val strokeAlpha = if (palette.isNightMode) 0x88 else 0x70
        cardContainer.background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor((bgAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(
                dp(2),
                (strokeAlpha shl 24) or (palette.primary and 0x00FFFFFF),
                dp(8).toFloat(),
                dp(6).toFloat()
            )
        }
        iconBadge.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.primaryContainer)
        }
        iconBadge.setColorFilter(palette.onPrimaryContainer)
        titleView.setTextColor(palette.onSurface)
        subtitleView.setTextColor(palette.onSurfaceVariant)
    }

}
