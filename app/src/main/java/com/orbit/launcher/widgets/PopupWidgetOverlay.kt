package com.orbit.launcher.widgets

import com.orbit.launcher.ui.dp
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.AttributeSet
import android.util.SizeF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.roundToInt

/**
 * Floating hardware-blurred pop-up widget overlay triggered by swiping up on an app icon.
 */
class PopupWidgetOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val scrim = View(context)
    private val card = LinearLayout(context)
    private val header = LinearLayout(context)
    private val titleView = TextView(context)
    private val changeBtn = TextView(context)
    private val closeBtn = ImageView(context)
    private val hostStage = FrameLayout(context)

    private var widgetHost: OrbitWidgetHost? = null
    private var appWidgetManager: AppWidgetManager? = null
    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var activeBinding: PopupWidgetBinding? = null
    private var closing: Boolean = false

    var onBlurProgress: ((Float) -> Unit)? = null
    var onChangeWidget: ((String) -> Unit)? = null
    var onClosed: (() -> Unit)? = null

    val isOpen: Boolean get() = visibility == VISIBLE && !closing

    init {
        visibility = GONE
        isClickable = true

        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scrim.setOnClickListener { close() }

        card.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            elevation = dp(12).toFloat()
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        header.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(0), dp(0), dp(10))
        }
        titleView.apply {
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        changeBtn.apply {
            text = context.getString(R.string.ws_change)
            textSize = 12f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        val changeWrap = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = context.getString(R.string.ws_change_popup_widget)
            setOnClickListener {
                val key = activeBinding?.appStorageKey ?: return@setOnClickListener
                close()
                onChangeWidget?.invoke(key)
            }
            addView(
                changeBtn,
                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
        }
        closeBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            contentDescription = context.getString(R.string.ws_close_popup_widget)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { close() }
        }

        header.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(changeWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
            marginEnd = dp(2)
        })
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(48), dp(48)))

        card.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(hostStage, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(220)))

        addView(
            card,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                marginStart = dp(18)
                marginEnd = dp(18)
            }
        )

        applyPalette(palette)
    }

    fun attach(host: OrbitWidgetHost, manager: AppWidgetManager) {
        this.widgetHost = host
        this.appWidgetManager = manager
    }

    fun applyPalette(palette: OrbitPalette, blurActive: Boolean = OrbitUi.blurEnabled) {
        this.palette = palette
        scrim.setBackgroundColor(OrbitUi.overlayScrimColor(palette, OrbitUi.OverlayScrimStyle.MODAL_CARD, blurActive))
        card.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(28).toFloat(),
            strokePx = dp(1),
            elevated = false,
            blurActive = blurActive
        )
        titleView.setTextColor(palette.onSurface)
        changeBtn.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(palette.primaryContainer)
        }
        changeBtn.setTextColor(palette.onPrimaryContainer)
        closeBtn.setColorFilter(palette.onSurfaceVariant)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val maxCardW = dp(520)
        val lp = card.layoutParams as? LayoutParams ?: return
        val desiredW = if (w > maxCardW + dp(36)) maxCardW else LayoutParams.MATCH_PARENT
        if (lp.width != desiredW) {
            lp.width = desiredW
            lp.gravity = Gravity.CENTER
            card.layoutParams = lp
        }
    }

    fun open(appLabel: String, binding: PopupWidgetBinding, originRect: Rect?): Boolean {
        val host = widgetHost ?: return false
        val mgr = appWidgetManager ?: return false
        val info = runCatching { mgr.getAppWidgetInfo(binding.appWidgetId) }.getOrNull() ?: return false
        val hostView = runCatching {
            host.createView(context.applicationContext, binding.appWidgetId, info) as OrbitWidgetHostView
        }.getOrNull() ?: return false

        activeBinding = binding
        titleView.text = "$appLabel Widget"
        hostStage.removeAllViews()
        val heightDp = binding.heightDp.coerceIn(140, 360)
        hostStage.layoutParams = hostStage.layoutParams.apply { height = dp(heightDp) }
        hostStage.addView(hostView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val widthDp = ((resources.displayMetrics.widthPixels - dp(64)) / resources.displayMetrics.density)
            .roundToInt().coerceAtLeast(220)
        runCatching {
            hostView.updateAppWidgetSize(Bundle(), listOf(SizeF(widthDp.toFloat(), heightDp.toFloat())))
        }
        hostView.post {
            val measuredW = (hostStage.width.takeIf { it > 0 }
                ?: (resources.displayMetrics.widthPixels - dp(64))) / resources.displayMetrics.density
            runCatching {
                hostView.updateAppWidgetSize(
                    Bundle(),
                    listOf(SizeF(measuredW.roundToInt().coerceAtLeast(220).toFloat(), heightDp.toFloat()))
                )
            }
        }

        closing = false
        scrim.isClickable = true
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_Y)

        alpha = 0f
        card.scaleX = 0.84f
        card.scaleY = 0.84f
        card.translationX = 0f
        card.translationY = originRect?.let { (it.centerY() - resources.displayMetrics.heightPixels / 2f) * 0.3f } ?: dp(40).toFloat()
        visibility = VISIBLE
        card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        PlatformCapabilities.requestHighRefreshRate(this)

        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            card,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = {
                card.setLayerType(View.LAYER_TYPE_NONE, null)
                PlatformCapabilities.clearRefreshRateHint(this)
            }
        )
        return true
    }

    fun close() {
        if (visibility != VISIBLE || closing) return
        closing = true
        scrim.isClickable = false
        card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        PlatformCapabilities.requestHighRefreshRate(this)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 0.88f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 0.88f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            0f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            onUpdate = { v -> if (closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) },
            onEnd = { canceled ->
                card.setLayerType(View.LAYER_TYPE_NONE, null)
                PlatformCapabilities.clearRefreshRateHint(this)
                if (!canceled && closing) {
                    closing = false
                    visibility = GONE
                    hostStage.removeAllViews()
                    alpha = 1f
                    card.scaleX = 1f
                    card.scaleY = 1f
                    card.translationX = 0f
                    card.translationY = 0f
                    onBlurProgress?.invoke(0f)
                    onClosed?.invoke()
                }
            }
        )
    }

    fun finishCloseImmediate() {
        if (!closing) return
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_Y)
        card.setLayerType(View.LAYER_TYPE_NONE, null)
        PlatformCapabilities.clearRefreshRateHint(this)
        closing = false
        visibility = GONE
        hostStage.removeAllViews()
        alpha = 1f
        card.scaleX = 1f
        card.scaleY = 1f
        card.translationX = 0f
        card.translationY = 0f
        onBlurProgress?.invoke(0f)
        onClosed?.invoke()
    }

    fun onPredictiveBackStart() {
        if (!isOpen) return
        card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        PlatformCapabilities.requestHighRefreshRate(this)
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
    }

    fun onPredictiveBackProgress(progress: Float, fromLeftEdge: Boolean) {
        if (!isOpen) return
        val p = progress.coerceIn(0f, 1f)
        val scale = 1f - 0.12f * p
        val dir = if (fromLeftEdge) 1f else -1f
        card.scaleX = scale
        card.scaleY = scale
        card.translationX = dir * dp(24) * p
        val nextAlpha = (1f - 0.38f * p).coerceIn(0.4f, 1f)
        alpha = nextAlpha
        onBlurProgress?.invoke(nextAlpha)
    }

    fun onPredictiveBackCancel() {
        if (!isOpen) return
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            card,
            DynamicAnimation.TRANSLATION_X,
            0f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = {
                card.setLayerType(View.LAYER_TYPE_NONE, null)
                PlatformCapabilities.clearRefreshRateHint(this)
            }
        )
    }

}
