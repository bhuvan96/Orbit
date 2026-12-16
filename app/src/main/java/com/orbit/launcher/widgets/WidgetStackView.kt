package com.orbit.launcher.widgets

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.AttributeSet
import android.util.SizeF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WidgetStackConfig
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure JVM-testable helper for selecting the cleanest display name underneath a home widget.
 * Prefers the owning app's concise name (e.g. "ChatGPT", "Calendar") and falls back to the
 * widget provider label if the app name is unavailable.
 */
object WidgetLabelFormatter {
    fun resolveDisplayLabel(appLabel: CharSequence?, providerLabel: CharSequence?): String {
        val app = appLabel?.toString()?.trim().orEmpty()
        if (app.isNotEmpty()) return app
        return providerLabel?.toString()?.trim().orEmpty()
    }
}

/**
 * Smart Widget Stack container.
 * Caches host views per widget ID for zero-lag card-deck vertical swiping with velocity flicks,
 * plus an enlarged touch-friendly dot rail on the right edge.
 */
class WidgetStackView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val cardContainer = FrameLayout(context)
    private val widgetStage = FrameLayout(context)
    private val dotRail = LinearLayout(context)
    private val emptyTrigger = TextView(context)
    private val widgetLabelView = TextView(context)

    private var widgetHost: OrbitWidgetHost? = null
    private var appWidgetManager: AppWidgetManager? = null
    private var config: WidgetStackConfig = WidgetStackConfig()
    private var snappedHeightPx: Int = 0
    private var palette: OrbitPalette = OrbitTheme.resolve(context)

    private val hostViewCache = LinkedHashMap<Int, OrbitWidgetHostView>()
    private val widgetLabelCache = HashMap<Int, String>()
    private var activeWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var activeHostView: OrbitWidgetHostView? = null
    private var peekWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var peekHostView: OrbitWidgetHostView? = null
    private var displayedLabelWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var showWidgetLabel: Boolean = false
    private var labelBandHeightPx: Int = 0

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var trackingSwipe = false

    var onAddWidgetRequested: (() -> Unit)? = null
    var onCycleWidget: ((Int) -> Unit)? = null
    var onOpenStackMenu: (() -> Unit)? = null
    var onWidgetLongPressArmed: ((rawX: Float, rawY: Float) -> Unit)? = null
    var onWidgetLongPressRelease: (() -> Unit)? = null
    var onWidgetDragAway: ((rawX: Float, rawY: Float) -> Boolean)? = null

    private val stackHighlightOverlay = View(context)
    private var stackDropHighlighted = false
    private val labelInterpolator = DecelerateInterpolator()

    init {
        clipChildren = false
        clipToPadding = false
        cardContainer.apply {
            clipChildren = false
            clipToPadding = false
        }
        addView(cardContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val cornerPx = dp(24).toFloat()
        widgetStage.apply {
            clipChildren = true
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
                }
            }
        }
        cardContainer.addView(widgetStage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        dotRail.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(8), dp(6), dp(8))
            visibility = GONE
            setOnClickListener {
                if (config.widgetIds.size > 1) {
                    cycleBy(1)
                }
            }
        }
        cardContainer.addView(
            dotRail,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = dp(8)
            }
        )

        emptyTrigger.apply {
            text = "Add Widget"
            textSize = 13f
            gravity = Gravity.CENTER
            compoundDrawablePadding = dp(6)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { onAddWidgetRequested?.invoke() }
            setOnLongClickListener {
                onOpenStackMenu?.invoke()
                true
            }
        }
        cardContainer.addView(emptyTrigger, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })

        stackHighlightOverlay.apply {
            visibility = GONE
            isClickable = false
            isFocusable = false
        }
        cardContainer.addView(stackHighlightOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        widgetLabelView.apply {
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            includeFontPadding = true
            setPadding(dp(4), dp(2), dp(4), 0)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            isClickable = false
            isFocusable = false
            visibility = GONE
        }
        addView(
            widgetLabelView,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(20)).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
        )

        applyPalette(palette)
    }

    fun attach(host: OrbitWidgetHost, manager: AppWidgetManager) {
        this.widgetHost = host
        this.appWidgetManager = manager
        if (showWidgetLabel && activeWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            updateWidgetLabelFor(activeWidgetId, animateDirection = 0)
        }
    }

    fun isBottomLabelEnabled(): Boolean = showWidgetLabel

    fun setWidgetLabelConfig(showLabel: Boolean, labelBandPx: Int) {
        val resolvedBand = if (showLabel) labelBandPx.coerceAtLeast(dp(18)) else 0
        val changed = showWidgetLabel != showLabel || labelBandHeightPx != resolvedBand
        showWidgetLabel = showLabel
        labelBandHeightPx = resolvedBand
        if (changed) {
            (cardContainer.layoutParams as? LayoutParams)?.let { lp ->
                if (lp.bottomMargin != resolvedBand) {
                    lp.bottomMargin = resolvedBand
                    cardContainer.layoutParams = lp
                }
            }
            (widgetLabelView.layoutParams as? LayoutParams)?.let { lp ->
                val targetH = resolvedBand.coerceAtLeast(dp(18))
                if (lp.height != targetH) {
                    lp.height = targetH
                    widgetLabelView.layoutParams = lp
                }
            }
        }
        if (!showWidgetLabel) {
            widgetLabelView.animate().cancel()
            widgetLabelView.visibility = GONE
            displayedLabelWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        } else if (activeWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            updateWidgetLabelFor(activeWidgetId, animateDirection = 0)
        }
    }

    fun setEditBorderVisible(enabled: Boolean, p: OrbitPalette = palette) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            cardContainer.foreground = if (enabled) {
                GradientDrawable().apply {
                    cornerRadius = dp(24).toFloat()
                    setStroke(dp(2), (0x77 shl 24) or (p.primary and 0x00FFFFFF))
                }
            } else {
                null
            }
        }
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val bgAlpha = if (palette.isNightMode) 0x48 else 0x5A
        emptyTrigger.background = OrbitUi.rippleCard(
            fillColor = (bgAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF),
            radiusPx = dp(20).toFloat(),
            palette = palette,
            strokeColor = (0x28 shl 24) or (palette.outlineVariant and 0x00FFFFFF),
            strokePx = dp(1)
        )
        emptyTrigger.setTextColor(palette.onSurface)
        val addDrawable = ContextCompat.getDrawable(context, R.drawable.ic_add)?.mutate()
        addDrawable?.setBounds(0, 0, dp(16), dp(16))
        addDrawable?.setTint(palette.primary)
        emptyTrigger.setCompoundDrawablesRelative(addDrawable, null, null, null)
        stackHighlightOverlay.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor((0x26 shl 24) or (palette.primary and 0x00FFFFFF))
            setStroke(dp(3), palette.primary)
        }
        widgetLabelView.setTextColor(OrbitTheme.homeLabelColor(palette))
        widgetLabelView.setShadowLayer(4f, 0f, 1.5f, OrbitTheme.homeLabelShadowColor(palette))
        renderDots()
    }

    fun setStackDropHighlight(highlighted: Boolean, p: OrbitPalette = palette) {
        if (stackDropHighlighted == highlighted) return
        stackDropHighlighted = highlighted
        if (highlighted) {
            stackHighlightOverlay.background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor((0x28 shl 24) or (p.primary and 0x00FFFFFF))
                setStroke(dp(3), p.primary)
            }
            stackHighlightOverlay.visibility = VISIBLE
            stackHighlightOverlay.bringToFront()
            SpringPhysics.animate(this, DynamicAnimation.SCALE_X, 1.04f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(this, DynamicAnimation.SCALE_Y, 1.04f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        } else {
            stackHighlightOverlay.visibility = GONE
            SpringPhysics.animate(this, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(this, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        }
    }

    fun exportLiveSnapshot(): Bitmap? {
        val w = width.takeIf { it > 0 } ?: return null
        val h = height.takeIf { it > 0 } ?: return null
        return runCatching {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            draw(canvas)
            bmp
        }.getOrNull()
    }

    fun cancelAllPendingTouch() {
        activeHostView?.cancelLongPressCheck()
        if (trackingSwipe) {
            trackingSwipe = false
            restoreInteractiveCancel()
        } else {
            resetPeek()
        }
        recycleVelocityTracker()
    }

    fun shouldClaimVerticalSwipe(): Boolean {
        if (config.widgetIds.size > 1) return true
        val host = activeHostView ?: return false
        return host.canScrollVerticallyInDirection(1) || host.canScrollVerticallyInDirection(-1)
    }

    fun setSnappedHeightPx(heightPx: Int) {
        val next = heightPx.coerceAtLeast(0)
        if (snappedHeightPx == next) return
        snappedHeightPx = next
        val totalTargetH = if (next > 0) next + labelBandHeightPx else 0
        if (totalTargetH > 0 && layoutParams != null && layoutParams.height != totalTargetH) {
            layoutParams = layoutParams.apply { height = totalTargetH }
        }
        activeHostView?.let { hv ->
            updateWidgetHostSize(hv)
            hv.post { updateWidgetHostSize(hv) }
        }
    }

    fun bindConfig(newConfig: WidgetStackConfig) {
        val oldActiveId = activeWidgetId
        val prevHeightDp = config.heightDp
        config = newConfig

        if (newConfig.widgetIds.isEmpty()) {
            hostViewCache.clear()
            widgetLabelCache.clear()
            widgetStage.removeAllViews()
            activeWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            activeHostView = null
            peekWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            peekHostView = null
            displayedLabelWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            widgetLabelView.visibility = GONE
            dotRail.visibility = GONE
            emptyTrigger.visibility = GONE
            visibility = GONE
            return
        }

        visibility = VISIBLE
        emptyTrigger.visibility = GONE
        val cardTargetH = if (snappedHeightPx > 0) {
            snappedHeightPx
        } else {
            dp(newConfig.heightDp.coerceIn(110, 420))
        }
        val targetH = cardTargetH + labelBandHeightPx
        val heightChanged = layoutParams != null && layoutParams.height != targetH
        if (heightChanged) {
            layoutParams = layoutParams.apply { height = targetH }
        }

        val validSet = newConfig.widgetIds.toSet()
        val cacheIt = hostViewCache.entries.iterator()
        while (cacheIt.hasNext()) {
            val (id, view) = cacheIt.next()
            if (id !in validSet) {
                widgetStage.removeView(view)
                cacheIt.remove()
            }
        }
        widgetLabelCache.keys.retainAll(validSet)

        val safeIndex = newConfig.activeIndex.coerceIn(0, newConfig.widgetIds.lastIndex)
        val nextActiveId = newConfig.widgetIds[safeIndex]

        if (nextActiveId != oldActiveId || activeHostView == null) {
            showWidget(nextActiveId, animateDirection = 0)
        } else {
            if (heightChanged || prevHeightDp != newConfig.heightDp) {
                activeHostView?.let { hv ->
                    updateWidgetHostSize(hv)
                    hv.post { updateWidgetHostSize(hv) }
                }
            }
            updateWidgetLabelFor(nextActiveId, animateDirection = 0)
        }
        renderDots()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (config.widgetIds.size <= 1) return false

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                trackingSwipe = false
                resetPeek()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dx) > touchSlop * 0.55f && abs(dx) >= abs(dy) * 1.1f) {
                    activeHostView?.cancelLongPressCheck()
                } else if (abs(dy) > touchSlop * 0.85f && abs(dy) > abs(dx) * 1.15f) {
                    val hostView = activeHostView
                    val canScroll = hostView?.canScrollVerticallyInDirection(dy.toInt()) ?: false
                    if (!canScroll) {
                        trackingSwipe = true
                        hostView?.cancelLongPressCheck()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                trackingSwipe = false
                recycleVelocityTracker()
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (config.widgetIds.size <= 1) return super.onTouchEvent(event)
        velocityTracker?.addMovement(event)

        val stageH = widgetStage.height.takeIf { it > 0 }?.toFloat() ?: dp(180).toFloat()
        val current = activeHostView

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                trackingSwipe = false
                resetPeek()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val rawDy = event.y - downY
                if (!trackingSwipe) {
                    if (abs(rawDy) > touchSlop * 0.85f && abs(rawDy) > abs(dx) * 1.15f) {
                        val canScroll = current?.canScrollVerticallyInDirection(rawDy.toInt()) ?: false
                        if (!canScroll) {
                            trackingSwipe = true
                            current?.cancelLongPressCheck()
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    } else if (abs(dx) > touchSlop && abs(dx) >= abs(rawDy) * 1.15f) {
                        recycleVelocityTracker()
                        parent?.requestDisallowInterceptTouchEvent(false)
                        return false
                    } else {
                        return true
                    }
                }
                if (!trackingSwipe) return true

                val progress = (abs(rawDy) / stageH).coerceIn(0f, 1f)
                val direction = if (rawDy < 0f) 1 else -1

                if (current != null) {
                    current.translationY = rawDy * 0.72f
                    val backScale = 1f - progress * 0.10f
                    current.scaleX = backScale
                    current.scaleY = backScale
                    current.alpha = 1f - progress * 0.35f
                }

                val targetId = adjacentWidgetId(direction)
                if (targetId != peekWidgetId) {
                    resetPeek()
                    if (targetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        val pv = obtainHostView(targetId)
                        if (pv != null) {
                            peekWidgetId = targetId
                            peekHostView = pv
                            pv.visibility = VISIBLE
                            pv.bringToFront()
                            dotRail.bringToFront()
                        }
                    }
                }
                peekHostView?.let { pv ->
                    val startOffset = direction * stageH * 0.55f
                    pv.translationY = startOffset + rawDy * 0.55f
                    val inScale = 0.94f + progress * 0.06f
                    pv.scaleX = inScale
                    pv.scaleY = inScale
                    pv.alpha = 0.35f + progress * 0.65f
                }
                if (showWidgetLabel) {
                    val previewId = if (progress >= 0.38f && peekWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        peekWidgetId
                    } else {
                        activeWidgetId
                    }
                    if (previewId != displayedLabelWidgetId) {
                        updateWidgetLabelFor(previewId, animateDirection = if (previewId == peekWidgetId) direction else -direction)
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val wasTracking = trackingSwipe
                val rawDy = event.y - downY
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                recycleVelocityTracker()
                trackingSwipe = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!wasTracking) return true

                val shouldFlip = abs(rawDy) > dp(26) || (abs(vy) > 650f && abs(rawDy) > dp(12))
                if (shouldFlip) {
                    val delta = if (rawDy < 0f) 1 else -1
                    cycleBy(delta, interactiveIncoming = true)
                } else {
                    restoreInteractiveCancel()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                val wasTracking = trackingSwipe
                recycleVelocityTracker()
                trackingSwipe = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (wasTracking) restoreInteractiveCancel()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun restoreInteractiveCancel() {
        activeHostView?.let { cur ->
            SpringPhysics.animate(cur, DynamicAnimation.TRANSLATION_Y, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(cur, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(cur, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(cur, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        }
        resetPeek()
        if (showWidgetLabel && activeWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            updateWidgetLabelFor(activeWidgetId, animateDirection = 0)
        }
    }

    private fun adjacentWidgetId(delta: Int): Int {
        val count = config.widgetIds.size
        if (count <= 1) return AppWidgetManager.INVALID_APPWIDGET_ID
        val nextIdx = ((config.activeIndex + delta) % count + count) % count
        return config.widgetIds[nextIdx]
    }

    private fun cycleBy(delta: Int, interactiveIncoming: Boolean = false) {
        val count = config.widgetIds.size
        if (count <= 1) return
        val next = ((config.activeIndex + delta) % count + count) % count
        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
        val nextId = config.widgetIds[next]
        config = config.copy(activeIndex = next)
        showWidget(nextId, animateDirection = delta, interactiveIncoming = interactiveIncoming)
        renderDots()
        onCycleWidget?.invoke(next)
    }

    private fun showWidget(
        appWidgetId: Int,
        animateDirection: Int,
        interactiveIncoming: Boolean = false
    ) {
        val nextView = obtainHostView(appWidgetId) ?: return
        val prevView = activeHostView

        if (prevView != null && prevView !== nextView) {
            prevView.animate().cancel()
            prevView.translationY = 0f
            prevView.scaleX = 1f
            prevView.scaleY = 1f
            prevView.alpha = 1f
            prevView.visibility = GONE
        }

        if (peekHostView !== nextView) {
            resetPeek()
        } else {
            peekHostView = null
            peekWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        }

        nextView.visibility = VISIBLE
        nextView.bringToFront()
        dotRail.bringToFront()
        activeWidgetId = appWidgetId
        activeHostView = nextView

        if (animateDirection != 0) {
            if (!interactiveIncoming) {
                nextView.translationY = animateDirection * dp(44).toFloat()
                nextView.scaleX = 0.94f
                nextView.scaleY = 0.94f
                nextView.alpha = 0.35f
            }
            SpringPhysics.animate(
                nextView,
                DynamicAnimation.TRANSLATION_Y,
                0f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(nextView, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(nextView, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(nextView, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        } else {
            nextView.translationY = 0f
            nextView.scaleX = 1f
            nextView.scaleY = 1f
            nextView.alpha = 1f
        }
        updateWidgetLabelFor(appWidgetId, animateDirection)
    }

    private fun resolveWidgetLabel(appWidgetId: Int): String {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return ""
        widgetLabelCache[appWidgetId]?.let { return it }
        val info = runCatching { appWidgetManager?.getAppWidgetInfo(appWidgetId) }.getOrNull()
            ?: return ""
        val pm = context.packageManager
        val appLabel = runCatching {
            val pkg = info.provider?.packageName
            if (!pkg.isNullOrBlank()) pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)) else null
        }.getOrNull()
        val providerLabel = runCatching { info.loadLabel(pm) }.getOrNull()
        val resolved = WidgetLabelFormatter.resolveDisplayLabel(appLabel, providerLabel)
        if (resolved.isNotEmpty()) {
            widgetLabelCache[appWidgetId] = resolved
        }
        return resolved
    }

    private fun updateWidgetLabelFor(appWidgetId: Int, animateDirection: Int) {
        if (!showWidgetLabel || appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            widgetLabelView.visibility = GONE
            displayedLabelWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            return
        }
        val label = resolveWidgetLabel(appWidgetId)
        val prevText = widgetLabelView.text?.toString().orEmpty()
        val changedWidget = displayedLabelWidgetId != appWidgetId
        displayedLabelWidgetId = appWidgetId
        if (label.isBlank()) {
            widgetLabelView.animate().cancel()
            widgetLabelView.text = ""
            widgetLabelView.visibility = INVISIBLE
            contentDescription = null
            return
        }
        widgetLabelView.visibility = VISIBLE
        widgetLabelView.text = label
        contentDescription = label
        if (animateDirection != 0 && changedWidget && prevText != label) {
            widgetLabelView.animate().cancel()
            widgetLabelView.translationY = animateDirection * dp(5).toFloat()
            widgetLabelView.alpha = 0f
            widgetLabelView.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(140L)
                .setInterpolator(labelInterpolator)
                .start()
        } else {
            widgetLabelView.animate().cancel()
            widgetLabelView.translationY = 0f
            widgetLabelView.alpha = 1f
        }
    }

    private fun bindHostViewCallbacks(hostView: OrbitWidgetHostView) {
        hostView.onWidgetLongPress = { onOpenStackMenu?.invoke() }
        hostView.onWidgetLongPressArmed = { rawX, rawY ->
            onWidgetLongPressArmed?.invoke(rawX, rawY)
        }
        hostView.onWidgetLongPressRelease = {
            onWidgetLongPressRelease?.invoke()
        }
        hostView.onWidgetDragAway = { rawX, rawY ->
            onWidgetDragAway?.invoke(rawX, rawY) == true
        }
    }

    private fun obtainHostView(appWidgetId: Int): OrbitWidgetHostView? {
        hostViewCache[appWidgetId]?.let { cached ->
            bindHostViewCallbacks(cached)
            return cached
        }
        val host = widgetHost ?: return null
        val mgr = appWidgetManager ?: return null
        val info = runCatching { mgr.getAppWidgetInfo(appWidgetId) }.getOrNull() ?: return null
        val hostView = runCatching {
            host.createView(context.applicationContext, appWidgetId, info) as OrbitWidgetHostView
        }.getOrNull() ?: return null

        bindHostViewCallbacks(hostView)
        hostView.visibility = GONE
        widgetStage.addView(hostView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        hostViewCache[appWidgetId] = hostView

        updateWidgetHostSize(hostView)
        hostView.post {
            if (hostViewCache.containsValue(hostView)) {
                updateWidgetHostSize(hostView)
            }
        }
        return hostView
    }

    private fun resetPeek() {
        peekHostView?.let { pv ->
            if (pv !== activeHostView) {
                pv.translationY = 0f
                pv.scaleX = 1f
                pv.scaleY = 1f
                pv.alpha = 1f
                pv.visibility = GONE
            }
        }
        peekHostView = null
        peekWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    }

    private fun renderDots() {
        val count = config.widgetIds.size
        if (count <= 1) {
            dotRail.visibility = GONE
            return
        }
        dotRail.visibility = VISIBLE
        dotRail.removeAllViews()
        dotRail.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor((0x66 shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF))
        }
        val activeIdx = config.activeIndex.coerceIn(0, count - 1)
        for (i in 0 until count) {
            val dot = View(context).apply {
                val isCurrent = i == activeIdx
                val size = if (isCurrent) dp(7) else dp(5)
                layoutParams = LinearLayout.LayoutParams(size, if (isCurrent) dp(14) else size).apply {
                    if (i > 0) topMargin = dp(4)
                }
                background = GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(if (isCurrent) palette.primary else palette.onSurfaceVariant)
                }
            }
            dotRail.addView(dot)
        }
    }

    private fun updateWidgetHostSize(hostView: OrbitWidgetHostView) {
        val pxWidth = width.takeIf { it > 0 }
            ?: widgetStage.width.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels - dp(40))
        val widthDp = (pxWidth / resources.displayMetrics.density).roundToInt().coerceAtLeast(56)
        val pxHeight = snappedHeightPx.takeIf { it > 0 }
            ?: cardContainer.height.takeIf { it > 0 }
            ?: (height - labelBandHeightPx).takeIf { it > 0 }
        val heightDp = if (pxHeight != null) {
            (pxHeight / resources.displayMetrics.density).roundToInt().coerceIn(56, 460)
        } else {
            config.heightDp.coerceIn(56, 460)
        }
        runCatching {
            hostView.updateAppWidgetSize(
                Bundle(),
                listOf(SizeF(widthDp.toFloat(), heightDp.toFloat()))
            )
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if ((w != oldw || h != oldh) && w > 0 && h > 0) {
            activeHostView?.let { hv ->
                post { updateWidgetHostSize(hv) }
            }
        }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
