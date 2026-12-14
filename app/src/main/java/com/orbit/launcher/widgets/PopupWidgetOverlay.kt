package com.orbit.launcher.widgets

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

    var onBlurProgress: ((Float) -> Unit)? = null
    var onChangeWidget: ((String) -> Unit)? = null
    var onClosed: (() -> Unit)? = null

    val isOpen: Boolean get() = visibility == VISIBLE

    init {
        visibility = GONE
        isClickable = true

        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scrim.setOnClickListener { close() }

        card.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            elevation = dp(12).toFloat()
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
            text = "Change"
            textSize = 12f
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener {
                val key = activeBinding?.appStorageKey ?: return@setOnClickListener
                close()
                onChangeWidget?.invoke(key)
            }
        }
        closeBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener { close() }
        }

        header.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(changeBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6)
        })
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(30), dp(30)))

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

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        scrim.setBackgroundColor(if (palette.isNightMode) 0x88080A0F.toInt() else 0x66EDF0F7.toInt())
        card.background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(palette.surfaceContainerHigh)
            setStroke(dp(1), (0x44 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        titleView.setTextColor(palette.onSurface)
        changeBtn.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(palette.primaryContainer)
        }
        changeBtn.setTextColor(palette.onPrimaryContainer)
        closeBtn.setColorFilter(palette.onSurfaceVariant)
    }

    fun open(appLabel: String, binding: PopupWidgetBinding, originRect: Rect?) {
        val host = widgetHost ?: return
        val mgr = appWidgetManager ?: return
        val info = runCatching { mgr.getAppWidgetInfo(binding.appWidgetId) }.getOrNull() ?: return
        val hostView = runCatching {
            host.createView(context.applicationContext, binding.appWidgetId, info) as OrbitWidgetHostView
        }.getOrNull() ?: return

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

        visibility = VISIBLE
        alpha = 0f
        card.scaleX = 0.84f
        card.scaleY = 0.84f
        card.translationY = originRect?.let { (it.centerY() - resources.displayMetrics.heightPixels / 2f) * 0.3f } ?: dp(40).toFloat()

        onBlurProgress?.invoke(1f)
        SpringPhysics.animate(this, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.TRANSLATION_Y, 0f, dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
    }

    fun close() {
        if (visibility != VISIBLE) return
        onBlurProgress?.invoke(0f)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 0.88f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 0.88f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            0f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            onEnd = {
                visibility = GONE
                hostStage.removeAllViews()
                alpha = 1f
                onClosed?.invoke()
            }
        )
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
