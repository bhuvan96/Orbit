package com.orbit.launcher.workspace

import com.orbit.launcher.R
import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import kotlin.math.roundToInt

/**
 * Spatial Page Manager carousel overlay.
 * Displays zoomed-out preview cards of every Home screen so users can reorder pages,
 * set any page as the Primary Home screen, jump directly to a page, add a new blank page,
 * or remove secondary pages.
 */
class PageManagerOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val rootCol = LinearLayout(context)
    private val headerRow = LinearLayout(context)
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val doneBtn = TextView(context)
    private val carouselScroll = HorizontalScrollView(context)
    private val carouselRow = LinearLayout(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var open: Boolean = false
    private var currentLayout: OrbitLayout? = null
    private var currentPageIdx: Int = 0

    var onSelectPage: ((pageIndex: Int) -> Unit)? = null
    var onReorderPage: ((fromIndex: Int, toIndex: Int) -> Unit)? = null
    var onSetPrimaryPage: ((pageId: String) -> Unit)? = null
    var onAddPage: (() -> Unit)? = null
    var onDeletePage: ((pageIndex: Int) -> Unit)? = null
    var onBlurProgress: ((Float) -> Unit)? = null
    var onDismissed: (() -> Unit)? = null

    val isOpen: Boolean get() = open

    init {
        visibility = GONE
        isClickable = true
        isFocusable = true
        elevation = dp(26).toFloat()

        rootCol.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(16))
        }

        headerRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val titleStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleView.apply {
            text = context.getString(R.string.ws_home_screens)
            textSize = 22f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        subtitleView.apply {
            text = context.getString(R.string.ws_tap_a_screen_to_jump_reorder_or_choose_your)
            textSize = 12.5f
        }
        titleStack.addView(titleView)
        titleStack.addView(subtitleView)

        doneBtn.apply {
            text = context.getString(R.string.ws_done)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minimumWidth = dp(64)
            minimumHeight = dp(48)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                dismiss()
            }
        }
        headerRow.addView(titleStack, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })
        headerRow.addView(doneBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))

        carouselScroll.apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        carouselRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        carouselScroll.addView(carouselRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        rootCol.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        rootCol.addView(
            carouselScroll,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        )
        addView(rootCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        applyPalette(palette)
    }

    fun applyInsets(topPx: Int, bottomPx: Int) {
        topInsetPx = topPx
        bottomInsetPx = bottomPx
        rootCol.setPadding(0, topPx + dp(12), 0, bottomPx + dp(16))
    }

    fun applyPalette(newPalette: OrbitPalette, blurActive: Boolean = OrbitUi.blurEnabled) {
        palette = newPalette
        setBackgroundColor(OrbitUi.overlayScrimColor(palette, OrbitUi.OverlayScrimStyle.FULL_SHEET, blurActive))
        titleView.setTextColor(palette.onSurface)
        subtitleView.setTextColor(palette.onSurfaceVariant)
        doneBtn.background = OrbitUi.rippleCard(
            fillColor = palette.primary,
            radiusPx = dp(22).toFloat(),
            palette = palette
        )
        doneBtn.setTextColor(palette.onPrimary)
        if (open) {
            currentLayout?.let { renderPages(it, currentPageIdx) }
        }
    }

    fun show(layout: OrbitLayout, activePageIndex: Int) {
        open = true
        currentLayout = layout
        currentPageIdx = activePageIndex.coerceIn(0, layout.effectivePages().lastIndex.coerceAtLeast(0))
        renderPages(layout, currentPageIdx)

        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(rootCol, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(rootCol, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(rootCol, DynamicAnimation.TRANSLATION_X)
        visibility = VISIBLE
        alpha = 0f
        rootCol.scaleX = 0.95f
        rootCol.scaleY = 0.95f
        rootCol.translationX = 0f
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (open) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(rootCol, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(rootCol, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        bringToFront()
    }

    fun refresh(layout: OrbitLayout, activePageIndex: Int) {
        if (!open) return
        currentLayout = layout
        currentPageIdx = activePageIndex.coerceIn(0, layout.effectivePages().lastIndex.coerceAtLeast(0))
        renderPages(layout, currentPageIdx)
    }

    fun dismiss() {
        if (!open) return
        open = false
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(rootCol, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.animate(rootCol, DynamicAnimation.TRANSLATION_X, 0f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(rootCol, DynamicAnimation.SCALE_X, 0.95f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(rootCol, DynamicAnimation.SCALE_Y, 0.95f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            0f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            onUpdate = { v -> if (!open) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) },
            onEnd = { canceled ->
                if (!canceled && !open) {
                    visibility = GONE
                    alpha = 1f
                    rootCol.scaleX = 1f
                    rootCol.scaleY = 1f
                    rootCol.translationX = 0f
                    onBlurProgress?.invoke(0f)
                    onDismissed?.invoke()
                }
            }
        )
    }

    fun dismissImmediate() {
        val wasVisible = open || visibility == VISIBLE
        open = false
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(rootCol, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(rootCol, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(rootCol, DynamicAnimation.TRANSLATION_X)
        visibility = GONE
        alpha = 1f
        rootCol.scaleX = 1f
        rootCol.scaleY = 1f
        rootCol.translationX = 0f
        if (wasVisible) {
            onBlurProgress?.invoke(0f)
            onDismissed?.invoke()
        }
    }

    fun onPredictiveBackStart() {
        if (!open) return
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(rootCol, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(rootCol, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(rootCol, DynamicAnimation.TRANSLATION_X)
    }

    fun onPredictiveBackProgress(progress: Float, fromLeftEdge: Boolean) {
        if (!open) return
        val p = progress.coerceIn(0f, 1f)
        val scale = 1f - 0.08f * p
        rootCol.scaleX = scale
        rootCol.scaleY = scale
        rootCol.translationX = (if (fromLeftEdge) 1f else -1f) * dp(24) * p
        val nextAlpha = (1f - 0.35f * p).coerceIn(0.45f, 1f)
        alpha = nextAlpha
        onBlurProgress?.invoke(nextAlpha)
    }

    fun onPredictiveBackCancel() {
        if (!open) return
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (open) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(rootCol, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(rootCol, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(rootCol, DynamicAnimation.TRANSLATION_X, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
    }

    private fun renderPages(layout: OrbitLayout, activeIdx: Int) {
        carouselRow.removeAllViews()
        val pages = layout.effectivePages()
        val primaryIdx = layout.primaryPageIndex()

        pages.forEachIndexed { idx, page ->
            val card = buildPageCard(
                page = page,
                index = idx,
                total = pages.size,
                isPrimary = idx == primaryIdx,
                isActive = idx == activeIdx
            )
            carouselRow.addView(
                card,
                LinearLayout.LayoutParams(dp(220), dp(370)).apply {
                    if (idx > 0) marginStart = dp(14)
                }
            )
        }

        if (pages.size < OrbitLayout.MAX_HOME_PAGES) {
            val addCard = buildAddPageCard()
            carouselRow.addView(
                addCard,
                LinearLayout.LayoutParams(dp(168), dp(370)).apply {
                    marginStart = dp(14)
                }
            )
        }
    }

    private fun buildPageCard(
        page: HomePage,
        index: Int,
        total: Int,
        isPrimary: Boolean,
        isActive: Boolean
    ): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(palette.surfaceContainerHigh)
                setStroke(
                    dp(if (isActive) 2 else 1),
                    if (isActive) palette.primary else palette.outlineVariant
                )
            }
        }

        // Top badge row: Screen # + Primary Star button
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val screenBadge = TextView(context).apply {
            text = if (isPrimary) "★ Main (${index + 1})" else "Screen ${index + 1}"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (isPrimary) palette.primary else palette.onSurface)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        topRow.addView(screenBadge, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        if (!isPrimary) {
            val makePrimaryBtn = TextView(context).apply {
                text = context.getString(R.string.ws_set_main)
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = OrbitUi.rippleCard(
                    fillColor = palette.primaryContainer,
                    radiusPx = dp(14).toFloat(),
                    palette = palette
                )
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                    onSetPrimaryPage?.invoke(page.id)
                }
            }
            topRow.addView(makePrimaryBtn)
        }
        card.addView(topRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Miniature spatial wireframe preview (tap to jump to this screen)
        val previewBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = OrbitUi.rippleCard(
                fillColor = palette.surface,
                radiusPx = dp(20).toFloat(),
                palette = palette,
                strokeColor = (0x38 shl 24) or (palette.outlineVariant and 0x00FFFFFF),
                strokePx = dp(1)
            )
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                onSelectPage?.invoke(index)
                dismiss()
            }
        }

        if (isPrimary) {
            val smartPill = View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor((0x66 shl 24) or (palette.primary and 0x00FFFFFF))
                }
            }
            previewBox.addView(
                smartPill,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(22)).apply {
                    bottomMargin = dp(8)
                }
            )
        }

        val summaryText = TextView(context).apply {
            val wCount = page.widgets.size
            val fCount = page.items.count { it is WorkspaceItem.Folder }
            val aCount = page.items.size - fCount
            text = buildString {
                if (wCount > 0) append("$wCount widget${if (wCount == 1) "" else "s"}\n")
                if (aCount > 0) append("$aCount app${if (aCount == 1) "" else "s"}")
                if (fCount > 0) {
                    if (aCount > 0) append(" · ")
                    append("$fCount folder${if (fCount == 1) "" else "s"}")
                }
                if (wCount == 0 && page.items.isEmpty()) append("Empty screen")
            }
            textSize = 12f
            setTextColor(palette.onSurfaceVariant)
            gravity = Gravity.CENTER
        }

        // Visual mini-dots grid reflecting density
        val dotsGrid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val totalSlotsToShow = (page.items.size + page.widgets.size * 3).coerceIn(0, 12)
        val dotRows = ((totalSlotsToShow + 3) / 4).coerceAtLeast(1)
        for (r in 0 until dotRows) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (c in 0 until 4) {
                val idxSlot = r * 4 + c
                val filled = idxSlot < totalSlotsToShow
                val dot = View(context).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(
                            if (filled) (0xAA shl 24) or (palette.primaryContainer and 0x00FFFFFF)
                            else (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
                        )
                    }
                }
                row.addView(
                    dot,
                    LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                )
            }
            dotsGrid.addView(row)
        }
        previewBox.addView(dotsGrid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        previewBox.addView(
            summaryText,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        )

        card.addView(
            previewBox,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(10)
                bottomMargin = dp(10)
            }
        )

        // Bottom controls row: ◀ Move Left | Delete | Move Right ▶
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val leftBtn = buildControlPill("◀", enabled = index > 0, destructive = false) {
            OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
            onReorderPage?.invoke(index, index - 1)
        }
        val rightBtn = buildControlPill("▶", enabled = index < total - 1, destructive = false) {
            OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
            onReorderPage?.invoke(index, index + 1)
        }
        controlsRow.addView(leftBtn, LinearLayout.LayoutParams(0, dp(42), 1f))
        if (total > 1 && !isPrimary) {
            val delBtn = buildControlPill("Delete", enabled = true, destructive = true) {
                OrbitUi.haptic(this, HapticFeedbackConstants.LONG_PRESS)
                onDeletePage?.invoke(index)
            }
            controlsRow.addView(
                delBtn,
                LinearLayout.LayoutParams(0, dp(42), 1.3f).apply {
                    marginStart = dp(6)
                    marginEnd = dp(6)
                }
            )
        } else {
            controlsRow.addView(View(context), LinearLayout.LayoutParams(dp(8), dp(1)))
        }
        controlsRow.addView(rightBtn, LinearLayout.LayoutParams(0, dp(42), 1f))

        card.addView(controlsRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun buildAddPageCard(): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = OrbitUi.rippleCard(
                fillColor = (0x88 shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF),
                radiusPx = dp(28).toFloat(),
                palette = palette,
                strokeColor = palette.primary,
                strokePx = dp(2)
            )
            addView(TextView(context).apply {
                text = "+"
                textSize = 36f
                setTextColor(palette.primary)
                gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = context.getString(R.string.ws_add_screen)
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            })
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                onAddPage?.invoke()
            }
        }
    }

    private fun buildControlPill(
        label: String,
        enabled: Boolean,
        destructive: Boolean,
        onClick: () -> Unit
    ): TextView {
        val fill = when {
            !enabled -> (0x44 shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF)
            destructive -> palette.errorContainer
            else -> palette.surfaceContainerHighest
        }
        val fg = when {
            !enabled -> (0x55 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF)
            destructive -> palette.onErrorContainer
            else -> palette.onSurface
        }
        return TextView(context).apply {
            text = label
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            isEnabled = enabled
            setTextColor(fg)
            background = OrbitUi.rippleCard(
                fillColor = fill,
                radiusPx = dp(18).toFloat(),
                palette = palette
            )
            setOnClickListener { if (enabled) onClick() }
        }
    }

}
