package com.orbit.launcher.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.PlatformCapabilities

/**
 * Shared runtime visual/haptic feedback preferences and micro-interaction helpers.
 */
object OrbitFeedback {

    @Volatile
    var hapticsEnabled: Boolean = true

    @Volatile
    var hapticIntensity: HapticIntensity = HapticIntensity.STANDARD

    @Volatile
    var blurEnabled: Boolean = true

    @Volatile
    var blurStyle: BlurStyle = BlurStyle.AUTO

    fun applyFeedbackPrefs(hapticsEnabled: Boolean, hapticIntensity: HapticIntensity) {
        this.hapticsEnabled = hapticsEnabled && hapticIntensity != HapticIntensity.OFF
        this.hapticIntensity = if (!hapticsEnabled) HapticIntensity.OFF else hapticIntensity
    }

    fun haptic(view: View, feedbackConstant: Int): Boolean {
        if (!hapticsEnabled || hapticIntensity == HapticIntensity.OFF) return false
        val effective = if (hapticIntensity == HapticIntensity.LIGHT) {
            HapticFeedbackConstants.CLOCK_TICK
        } else {
            feedbackConstant
        }
        return view.performHapticFeedback(effective)
    }

    fun haptic(view: View, preset: HapticPreset): Boolean {
        if (!hapticsEnabled || hapticIntensity == HapticIntensity.OFF) return false
        return view.performHapticFeedback(
            PlatformCapabilities.resolveHapticConstant(preset, hapticIntensity)
        )
    }

    fun highlightRowPulse(target: View, palette: OrbitPalette) {
        val baseRgb = palette.primaryContainer and 0x00FFFFFF
        val overlay = GradientDrawable().apply {
            cornerRadius = target.dp(OrbitRadii.CARD_OUTER).toFloat()
            setColor((0x72 shl 24) or baseRgb)
        }
        target.foreground = overlay
        val animator = ValueAnimator.ofInt(0x78, 0).apply {
            duration = 550L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val alpha = anim.animatedValue as Int
                overlay.setColor((alpha shl 24) or baseRgb)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (target.foreground === overlay) {
                        target.foreground = null
                    }
                }

                override fun onAnimationCancel(animation: Animator) {
                    if (target.foreground === overlay) {
                        target.foreground = null
                    }
                }
            })
        }
        animator.start()
    }
}
