package com.orbit.launcher.widgets

import com.orbit.launcher.ui.dp
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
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
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WidgetStackConfig
import java.util.concurrent.Executors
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
 * Pure JVM-testable vertical swipe decision math for stacked widgets.
 */
object WidgetStackSwipeMath {
    fun shouldInterceptVertical(dx: Float, dy: Float, touchSlopPx: Float): Boolean {
        val absDx = abs(dx)
        val absDy = abs(dy)
        return absDy > touchSlopPx * 0.55f && absDy >= absDx * 0.72f
    }

    fun isInSwipeEdgeRail(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        rightRailPx: Float,
        verticalEdgePx: Float
    ): Boolean {
        if (width <= 0f || height <= 0f) return false
        return x >= width - rightRailPx || y <= verticalEdgePx || y >= height - verticalEdgePx
    }

    fun shouldCommitSwipe(
        rawDy: Float,
        velocityY: Float,
        stageHeightPx: Float,
        minDistanceCapPx: Float,
        minFlickDistancePx: Float,
        minFlickVelocityPxPerSec: Float = 260f
    ): Boolean {
        val absDy = abs(rawDy)
        val distThreshold = (stageHeightPx * 0.14f).coerceIn(minFlickDistancePx * 1.5f, minDistanceCapPx)
        if (absDy >= distThreshold) return true
        val velocityAgrees = (velocityY < 0f && rawDy < 0f) || (velocityY > 0f && rawDy > 0f)
        if (velocityAgrees && abs(velocityY) >= minFlickVelocityPxPerSec && absDy >= minFlickDistancePx) {
            return true
        }
        val velocityOpposes = (velocityY > 0f && rawDy < 0f) || (velocityY < 0f && rawDy > 0f)
        return absDy >= minFlickDistancePx * 1.35f && !(velocityOpposes && abs(velocityY) >= minFlickVelocityPxPerSec)
    }

    fun shouldCommitQuickFlickOnUp(
        dx: Float,
        dy: Float,
        velocityY: Float,
        stageHeightPx: Float,
        minDistanceCapPx: Float,
        minFlickDistancePx: Float
    ): Boolean {
        val absDx = abs(dx)
        val absDy = abs(dy)
        if (absDy < minFlickDistancePx || absDy < absDx * 0.72f) return false
        return shouldCommitSwipe(
            rawDy = dy,
            velocityY = velocityY,
            stageHeightPx = stageHeightPx,
            minDistanceCapPx = minDistanceCapPx,
            minFlickDistancePx = minFlickDistancePx
        )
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
    private val dotRail = FrameLayout(context)
    private val dotPill = LinearLayout(context)
    private val emptyTrigger = TextView(context)
    private val restorePlaceholderCard = LinearLayout(context)
    private val restoreIconView = android.widget.ImageView(context)
    private val restoreTextCol = LinearLayout(context)
    private val restoreTitleView = TextView(context)
    private val restoreSubtitleView = TextView(context)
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
    private var pendingRestoreActive: Boolean = false
    private var pendingRestoreErrorState: Boolean = false

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocityTracker: VelocityTracker? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var lastMoveDy = 0f
    private var trackingSwipe = false
    private var childClaimedVerticalScroll = false
    private var lastLocalCycleAtMs = 0L
    private var lastLocalCycleIndex = -1

    var onAddWidgetRequested: (() -> Unit)? = null
    var onRestorePendingWidget: (() -> Unit)? = null
    var onCycleWidget: ((Int) -> Unit)? = null
    var onOpenStackMenu: (() -> Unit)? = null
    var onWidgetLongPressArmed: ((rawX: Float, rawY: Float) -> Unit)? = null
    var onWidgetLongPressRelease: (() -> Unit)? = null
    var onWidgetDragAway: ((rawX: Float, rawY: Float) -> Boolean)? = null

    val isUserInteracting: Boolean
        get() = trackingSwipe || activePointerId != MotionEvent.INVALID_POINTER_ID

    private val stackHighlightOverlay = View(context)
    private var stackDropHighlighted = false
    private val labelInterpolator = DecelerateInterpolator()
    private val editBorderDrawable = GradientDrawable().apply { cornerRadius = dp(24).toFloat() }
    private val stackHighlightDrawable = GradientDrawable().apply { cornerRadius = dp(24).toFloat() }
    private val dotPillDrawable = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }
    private val lastHostSizeMap = HashMap<Int, Long>()
    private var swipeHwLayerActive = false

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

        dotPill.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(8), dp(6), dp(8))
        }
        dotRail.apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            visibility = GONE
            setOnClickListener {
                if (config.widgetIds.size > 1) {
                    cycleBy(1)
                }
            }
            addView(
                dotPill,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                    marginEnd = dp(8)
                }
            )
        }
        cardContainer.addView(
            dotRail,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
        )

        emptyTrigger.apply {
            text = context.getString(R.string.ws_add_widget)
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

        restorePlaceholderCard.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = GONE
            isClickable = true
            isFocusable = true
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { onRestorePendingWidget?.invoke() }
            setOnLongClickListener {
                onOpenStackMenu?.invoke()
                true
            }
        }
        restoreIconView.apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }
        restoreTextCol.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        restoreTitleView.apply {
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        restoreSubtitleView.apply {
            textSize = 11.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }
        restoreTextCol.addView(restoreTitleView)
        restoreTextCol.addView(restoreSubtitleView, LinearLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        restorePlaceholderCard.addView(restoreIconView, LinearLayout.LayoutParams(dp(28), dp(28)))
        restorePlaceholderCard.addView(restoreTextCol, LinearLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT
        ))
        cardContainer.addView(restorePlaceholderCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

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
        val resolvedBand = if (showLabel && labelBandPx > 0) labelBandPx else 0
        val effectiveShow = showLabel && resolvedBand > 0
        val changed = showWidgetLabel != effectiveShow || labelBandHeightPx != resolvedBand
        showWidgetLabel = effectiveShow
        labelBandHeightPx = resolvedBand
        if (changed) {
            (cardContainer.layoutParams as? LayoutParams)?.let { lp ->
                if (lp.bottomMargin != resolvedBand) {
                    lp.bottomMargin = resolvedBand
                    cardContainer.layoutParams = lp
                }
            }
            (widgetLabelView.layoutParams as? LayoutParams)?.let { lp ->
                val targetH = resolvedBand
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
                editBorderDrawable.setStroke(dp(2), (0x77 shl 24) or (p.primary and 0x00FFFFFF))
                editBorderDrawable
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
        stackHighlightDrawable.setColor((0x26 shl 24) or (palette.primary and 0x00FFFFFF))
        stackHighlightDrawable.setStroke(dp(3), palette.primary)
        stackHighlightOverlay.background = stackHighlightDrawable
        widgetLabelView.setTextColor(OrbitTheme.homeLabelColor(palette))
        widgetLabelView.setShadowLayer(4f, 0f, 1.5f, OrbitTheme.homeLabelShadowColor(palette))
        styleRestorePlaceholder(palette)
        renderDots()
    }

    private fun styleRestorePlaceholder(p: OrbitPalette) {
        val bgAlpha = if (p.isNightMode) 0x80 else 0xA6
        val fill = (bgAlpha shl 24) or (p.surfaceContainerHigh and 0x00FFFFFF)
        val stroke = (0x44 shl 24) or (p.outlineVariant and 0x00FFFFFF)
        restorePlaceholderCard.background = OrbitUi.rippleCard(
            fillColor = fill,
            radiusPx = dp(24).toFloat(),
            palette = p,
            strokeColor = stroke,
            strokePx = dp(1)
        )
        restoreTitleView.setTextColor(p.onSurface)
        restoreSubtitleView.setTextColor(if (pendingRestoreErrorState) p.error else p.primary)
    }

    fun setStackDropHighlight(highlighted: Boolean, p: OrbitPalette = palette) {
        if (stackDropHighlighted == highlighted) return
        stackDropHighlighted = highlighted
        if (highlighted) {
            stackHighlightDrawable.setColor((0x28 shl 24) or (p.primary and 0x00FFFFFF))
            stackHighlightDrawable.setStroke(dp(3), p.primary)
            stackHighlightOverlay.background = stackHighlightDrawable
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
        activePointerId = MotionEvent.INVALID_POINTER_ID
        lastMoveDy = 0f
        childClaimedVerticalScroll = false
        if (trackingSwipe) {
            trackingSwipe = false
            restoreInteractiveCancel()
        } else {
            resetPeek()
        }
        recycleVelocityTracker()
    }

    fun isSwipeInFlight(): Boolean = trackingSwipe

    fun syncActiveIndexFromStore(activeIndex: Int, animate: Boolean = false) {
        if (trackingSwipe || config.widgetIds.isEmpty()) return
        val safeIndex = activeIndex.coerceIn(0, config.widgetIds.lastIndex)
        if (lastLocalCycleIndex >= 0) {
            if (safeIndex == lastLocalCycleIndex) {
                lastLocalCycleIndex = -1
            } else if ((SystemClock.uptimeMillis() - lastLocalCycleAtMs) < 400L) {
                return
            } else {
                lastLocalCycleIndex = -1
            }
        }
        if (safeIndex == config.activeIndex && config.widgetIds[safeIndex] == activeWidgetId) return
        val prevIndex = config.activeIndex
        config = config.copy(activeIndex = safeIndex)
        val dir = if (animate && activeHostView != null) {
            if (safeIndex >= prevIndex) 1 else -1
        } else {
            0
        }
        showWidget(config.widgetIds[safeIndex], animateDirection = dir)
        renderDots()
    }

    fun shouldClaimVerticalSwipe(): Boolean {
        if (config.widgetIds.size > 1) return true
        val host = activeHostView ?: return false
        return host.canScrollVerticallyInDirection(1) || host.canScrollVerticallyInDirection(-1)
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (config.widgetIds.size > 1 && disallowIntercept) {
            // Keep parent ViewPager2 out of the way, and never let inner RemoteViews
            // ListView/ScrollView lock out WidgetStackView's vertical stack swipes.
            parent?.requestDisallowInterceptTouchEvent(true)
            return
        }
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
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

    fun bindPendingRestore(
        title: String,
        subtitle: String,
        iconDrawable: android.graphics.drawable.Drawable?,
        isErrorState: Boolean
    ) {
        pendingRestoreActive = true
        pendingRestoreErrorState = isErrorState
        config = WidgetStackConfig()
        hostViewCache.clear()
        widgetLabelCache.clear()
        widgetStage.removeAllViews()
        activeWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        activeHostView = null
        peekWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        peekHostView = null
        displayedLabelWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        dotRail.visibility = GONE
        emptyTrigger.visibility = GONE
        visibility = VISIBLE

        val cardTargetH = if (snappedHeightPx > 0) snappedHeightPx else dp(config.heightDp.coerceIn(110, 420))
        val targetH = cardTargetH + labelBandHeightPx
        if (layoutParams != null && layoutParams.height != targetH) {
            layoutParams = layoutParams.apply { height = targetH }
        }

        val compactRow = cardTargetH < dp(104)
        restorePlaceholderCard.orientation = if (compactRow) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        restorePlaceholderCard.gravity = Gravity.CENTER
        restorePlaceholderCard.setPadding(dp(14), dp(if (compactRow) 8 else 12), dp(14), dp(if (compactRow) 8 else 12))
        restoreIconView.layoutParams = LinearLayout.LayoutParams(
            dp(if (compactRow) 24 else 32),
            dp(if (compactRow) 24 else 32)
        ).apply {
            if (compactRow) {
                marginEnd = dp(10)
                bottomMargin = 0
            } else {
                marginEnd = 0
                bottomMargin = dp(6)
            }
        }
        restoreTextCol.gravity = if (compactRow) Gravity.START else Gravity.CENTER_HORIZONTAL
        restoreTitleView.gravity = if (compactRow) Gravity.START else Gravity.CENTER
        restoreSubtitleView.gravity = if (compactRow) Gravity.START else Gravity.CENTER
        restoreTitleView.text = title
        restoreSubtitleView.text = subtitle
        restoreIconView.setImageDrawable(iconDrawable)
        styleRestorePlaceholder(palette)
        restorePlaceholderCard.visibility = VISIBLE
        contentDescription = "$title. $subtitle"

        if (showWidgetLabel) {
            widgetLabelView.animate().cancel()
            widgetLabelView.text = title
            widgetLabelView.visibility = VISIBLE
            widgetLabelView.alpha = 1f
            widgetLabelView.translationY = 0f
        } else {
            widgetLabelView.visibility = GONE
        }
    }

    fun bindConfig(newConfig: WidgetStackConfig, animateChange: Boolean = false) {
        val oldActiveId = activeWidgetId
        val oldIndex = config.widgetIds.indexOf(oldActiveId)
        val prevHeightDp = config.heightDp
        lastLocalCycleIndex = -1
        lastLocalCycleAtMs = 0L
        pendingRestoreActive = false
        pendingRestoreErrorState = false
        restorePlaceholderCard.visibility = GONE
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
            val dir = if (animateChange && oldActiveId != AppWidgetManager.INVALID_APPWIDGET_ID && activeHostView != null) {
                if (oldIndex < 0 || safeIndex >= oldIndex) 1 else -1
            } else {
                0
            }
            showWidget(nextActiveId, animateDirection = dir)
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

    private fun isInEdgeSwipeRail(x: Float, y: Float): Boolean {
        val stageW = widgetStage.width.takeIf { it > 0 }?.toFloat() ?: width.toFloat()
        val stageH = widgetStage.height.takeIf { it > 0 }?.toFloat() ?: height.toFloat()
        return WidgetStackSwipeMath.isInSwipeEdgeRail(
            x = x - (cardContainer.left + widgetStage.left),
            y = y - (cardContainer.top + widgetStage.top),
            width = stageW,
            height = stageH,
            rightRailPx = dp(52).toFloat(),
            verticalEdgePx = dp(24).toFloat()
        )
    }

    private fun canActiveWidgetScrollForSwipe(dy: Float): Boolean {
        val hostView = activeHostView ?: return false
        if (isInEdgeSwipeRail(downX, downY)) return false
        return hostView.canScrollVerticallyAt(
            xInHost = downX - (cardContainer.left + widgetStage.left),
            yInHost = downY - (cardContainer.top + widgetStage.top),
            dy = dy.toInt()
        )
    }

    private fun cancelHostSprings(view: View) {
        view.animate().cancel()
        SpringPhysics.cancel(view, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(view, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(view, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(view, DynamicAnimation.ALPHA)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (config.widgetIds.size <= 1) return false

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                downX = ev.x
                downY = ev.y
                lastMoveDy = 0f
                trackingSwipe = false
                childClaimedVerticalScroll = false
                resetPeek()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                // Pre-warm next adjacent stacked widget on ACTION_DOWN instead of ACTION_MOVE
                if (config.widgetIds.size > 1) {
                    val nextId = adjacentWidgetId(1)
                    if (nextId != AppWidgetManager.INVALID_APPWIDGET_ID && nextId != activeWidgetId) {
                        obtainHostView(nextId)
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val pIdx = ev.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                velocityTracker?.addMovement(ev)
                if (childClaimedVerticalScroll) return false
                val dx = ev.getX(pIdx) - downX
                val dy = ev.getY(pIdx) - downY
                lastMoveDy = dy
                if (WidgetStackSwipeMath.shouldInterceptVertical(dx, dy, touchSlop.toFloat())) {
                    if (canActiveWidgetScrollForSwipe(dy)) {
                        childClaimedVerticalScroll = true
                        activeHostView?.cancelLongPressCheck()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return false
                    }
                    trackingSwipe = true
                    setSwipeHwLayerActive(true)
                    PlatformCapabilities.requestHighRefreshRate(this)
                    activeHostView?.let { hv ->
                        hv.cancelLongPressCheck()
                        cancelHostSprings(hv)
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                } else if (abs(dx) > touchSlop * 0.9f && abs(dx) >= abs(dy) * 1.4f) {
                    activeHostView?.cancelLongPressCheck()
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val liftedIdx = ev.actionIndex
                if (ev.getPointerId(liftedIdx) == activePointerId) {
                    val nextIdx = if (liftedIdx == 0) 1 else 0
                    if (nextIdx < ev.pointerCount) {
                        activePointerId = ev.getPointerId(nextIdx)
                        downX = ev.getX(nextIdx)
                        downY = ev.getY(nextIdx)
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                val pIdx = ev.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                val dx = ev.getX(pIdx) - downX
                val dy = ev.getY(pIdx) - downY
                velocityTracker?.addMovement(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                val stageH = widgetStage.height.takeIf { it > 0 }?.toFloat() ?: dp(180).toFloat()
                val commitFastFlick = !childClaimedVerticalScroll &&
                    !canActiveWidgetScrollForSwipe(dy) &&
                    WidgetStackSwipeMath.shouldCommitQuickFlickOnUp(
                        dx = dx,
                        dy = dy,
                        velocityY = vy,
                        stageHeightPx = stageH,
                        minDistanceCapPx = dp(14).toFloat(),
                        minFlickDistancePx = dp(10).toFloat()
                    )
                activePointerId = MotionEvent.INVALID_POINTER_ID
                lastMoveDy = 0f
                trackingSwipe = false
                childClaimedVerticalScroll = false
                recycleVelocityTracker()
                if (commitFastFlick) {
                    activeHostView?.cancelLongPressCheck()
                    cycleBy(if (dy < 0f) 1 else -1, interactiveIncoming = false)
                    return true
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                lastMoveDy = 0f
                trackingSwipe = false
                childClaimedVerticalScroll = false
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
                activePointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                lastMoveDy = 0f
                trackingSwipe = false
                resetPeek()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                val nextId = adjacentWidgetId(1)
                if (nextId != AppWidgetManager.INVALID_APPWIDGET_ID && nextId != activeWidgetId) {
                    obtainHostView(nextId)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val pIdx = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                val dx = event.getX(pIdx) - downX
                val rawDy = event.getY(pIdx) - downY
                lastMoveDy = rawDy
                if (!trackingSwipe) {
                    if (!canActiveWidgetScrollForSwipe(rawDy) &&
                        WidgetStackSwipeMath.shouldInterceptVertical(dx, rawDy, touchSlop.toFloat())
                    ) {
                        trackingSwipe = true
                        setSwipeHwLayerActive(true)
                        PlatformCapabilities.requestHighRefreshRate(this)
                        current?.let { hv ->
                            hv.cancelLongPressCheck()
                            cancelHostSprings(hv)
                        }
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else if (abs(dx) > touchSlop * 1.15f && abs(dx) >= abs(rawDy) * 1.5f) {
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
                    cancelHostSprings(current)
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
                            cancelHostSprings(pv)
                            if (swipeHwLayerActive) {
                                pv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                            }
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

            MotionEvent.ACTION_POINTER_UP -> {
                val liftedIdx = event.actionIndex
                if (event.getPointerId(liftedIdx) == activePointerId) {
                    val nextIdx = if (liftedIdx == 0) 1 else 0
                    if (nextIdx < event.pointerCount) {
                        activePointerId = event.getPointerId(nextIdx)
                        downX = event.getX(nextIdx)
                        downY = event.getY(nextIdx)
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val wasTracking = trackingSwipe
                val pIdx = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                val dx = event.getX(pIdx) - downX
                val rawDy = event.getY(pIdx) - downY
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                recycleVelocityTracker()
                activePointerId = MotionEvent.INVALID_POINTER_ID
                lastMoveDy = 0f
                trackingSwipe = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!wasTracking) {
                    val commitFastFlick = !canActiveWidgetScrollForSwipe(rawDy) &&
                        WidgetStackSwipeMath.shouldCommitQuickFlickOnUp(
                            dx = dx,
                            dy = rawDy,
                            velocityY = vy,
                            stageHeightPx = stageH,
                            minDistanceCapPx = dp(14).toFloat(),
                            minFlickDistancePx = dp(10).toFloat()
                        )
                    if (commitFastFlick) {
                        cycleBy(if (rawDy < 0f) 1 else -1, interactiveIncoming = false)
                    }
                    return true
                }

                val shouldFlip = WidgetStackSwipeMath.shouldCommitSwipe(
                    rawDy = rawDy,
                    velocityY = vy,
                    stageHeightPx = stageH,
                    minDistanceCapPx = dp(14).toFloat(),
                    minFlickDistancePx = dp(8).toFloat()
                )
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
                activePointerId = MotionEvent.INVALID_POINTER_ID
                lastMoveDy = 0f
                trackingSwipe = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (wasTracking) restoreInteractiveCancel()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun setSwipeHwLayerActive(active: Boolean) {
        if (swipeHwLayerActive == active) return
        swipeHwLayerActive = active
        val layerType = if (active) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        activeHostView?.setLayerType(layerType, null)
        peekHostView?.setLayerType(layerType, null)
    }

    private fun restoreInteractiveCancel() {
        val cur = activeHostView
        if (cur != null) {
            SpringPhysics.animate(cur, DynamicAnimation.TRANSLATION_Y, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM) {
                setSwipeHwLayerActive(false)
                PlatformCapabilities.clearRefreshRateHint(this)
            }
            SpringPhysics.animate(cur, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(cur, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(cur, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        } else {
            setSwipeHwLayerActive(false)
            PlatformCapabilities.clearRefreshRateHint(this)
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
        lastLocalCycleAtMs = SystemClock.uptimeMillis()
        lastLocalCycleIndex = next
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
        val wasPeekingNext = interactiveIncoming && peekHostView === nextView

        if (prevView != null && prevView !== nextView) {
            cancelHostSprings(prevView)
            prevView.setLayerType(View.LAYER_TYPE_NONE, null)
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

        cancelHostSprings(nextView)
        nextView.visibility = VISIBLE
        nextView.bringToFront()
        dotRail.bringToFront()
        activeWidgetId = appWidgetId
        activeHostView = nextView

        if (animateDirection != 0) {
            swipeHwLayerActive = true
            nextView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            PlatformCapabilities.requestHighRefreshRate(this)
            if (!wasPeekingNext) {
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
                stiffness = SpringForce.STIFFNESS_MEDIUM,
                onEnd = {
                    if (activeHostView === nextView) {
                        setSwipeHwLayerActive(false)
                    } else {
                        nextView.setLayerType(View.LAYER_TYPE_NONE, null)
                    }
                    PlatformCapabilities.clearRefreshRateHint(this)
                }
            )
            SpringPhysics.animate(nextView, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(nextView, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(nextView, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        } else {
            setSwipeHwLayerActive(false)
            PlatformCapabilities.clearRefreshRateHint(this)
            nextView.translationY = 0f
            nextView.scaleX = 1f
            nextView.scaleY = 1f
            nextView.alpha = 1f
        }
        updateWidgetLabelFor(appWidgetId, animateDirection)
    }

    private fun resolveWidgetLabelBlocking(appWidgetId: Int): String {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return ""
        val info = runCatching { appWidgetManager?.getAppWidgetInfo(appWidgetId) }.getOrNull()
            ?: return ""
        val pm = context.packageManager
        val appLabel = runCatching {
            val pkg = info.provider?.packageName
            if (!pkg.isNullOrBlank()) pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)) else null
        }.getOrNull()
        val providerLabel = runCatching { info.loadLabel(pm) }.getOrNull()
        return WidgetLabelFormatter.resolveDisplayLabel(appLabel, providerLabel)
    }

    private fun updateWidgetLabelFor(appWidgetId: Int, animateDirection: Int) {
        if (!showWidgetLabel || appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            widgetLabelView.visibility = GONE
            displayedLabelWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            return
        }
        val cachedLabel = widgetLabelCache[appWidgetId]
        if (cachedLabel != null) {
            applyResolvedWidgetLabel(appWidgetId, cachedLabel, animateDirection)
            return
        }
        val prevDisplayed = displayedLabelWidgetId
        if (prevDisplayed != appWidgetId) {
            widgetLabelView.animate().cancel()
            widgetLabelView.text = ""
            widgetLabelView.visibility = INVISIBLE
            contentDescription = null
            displayedLabelWidgetId = appWidgetId
        }
        LABEL_EXECUTOR.execute {
            val resolved = resolveWidgetLabelBlocking(appWidgetId)
            post {
                if (resolved.isNotEmpty()) {
                    widgetLabelCache[appWidgetId] = resolved
                }
                if (isAttachedToWindow && showWidgetLabel && displayedLabelWidgetId == appWidgetId) {
                    applyResolvedWidgetLabel(appWidgetId, resolved, animateDirection)
                }
            }
        }
    }

    private fun applyResolvedWidgetLabel(appWidgetId: Int, label: String, animateDirection: Int) {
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
                cancelHostSprings(pv)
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
            dotRail.contentDescription = null
            return
        }
        dotRail.visibility = VISIBLE
        dotPillDrawable.setColor((0x66 shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF))
        dotPill.background = dotPillDrawable
        val activeIdx = config.activeIndex.coerceIn(0, count - 1)
        dotRail.contentDescription = "Widget ${activeIdx + 1} of $count. Tap for next widget"
        val reuseDots = dotPill.childCount == count
        if (!reuseDots) {
            dotPill.removeAllViews()
        }
        val activeW = dp(7)
        val activeH = dp(14)
        val inactiveSize = dp(5)
        val marginTop = dp(4)
        val cornerR = dp(4).toFloat()
        for (i in 0 until count) {
            val isCurrent = i == activeIdx
            val w = if (isCurrent) activeW else inactiveSize
            val h = if (isCurrent) activeH else inactiveSize
            val dot = if (reuseDots) {
                dotPill.getChildAt(i)
            } else {
                View(context).also { v ->
                    v.background = GradientDrawable().apply { cornerRadius = cornerR }
                    dotPill.addView(v, LinearLayout.LayoutParams(w, h).apply {
                        if (i > 0) topMargin = marginTop
                    })
                }
            }
            val lp = dot.layoutParams as? LinearLayout.LayoutParams
            if (lp != null && (lp.width != w || lp.height != h)) {
                lp.width = w
                lp.height = h
                dot.layoutParams = lp
            }
            val bg = (dot.background as? GradientDrawable) ?: GradientDrawable().also {
                it.cornerRadius = cornerR
                dot.background = it
            }
            bg.setColor(if (isCurrent) palette.primary else palette.onSurfaceVariant)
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
        val packedSize = (widthDp.toLong() shl 32) or (heightDp.toLong() and 0xFFFFFFFFL)
        val hostId = hostView.appWidgetId
        if (lastHostSizeMap[hostId] == packedSize) return
        lastHostSizeMap[hostId] = packedSize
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        hostViewCache.values.forEach { bindHostViewCallbacks(it) }
    }

    override fun onDetachedFromWindow() {
        recycleVelocityTracker()
        hostViewCache.values.forEach { it.clearCallbacks() }
        super.onDetachedFromWindow()
    }


    companion object {
        private val LABEL_EXECUTOR = Executors.newSingleThreadExecutor { r ->
            Thread(r, "orbit-widget-label").apply { isDaemon = true }
        }
    }
}
