package com.orbit.launcher.core

import android.app.Activity
import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.View
import android.view.WindowManager

/**
 * Hardware blur engine for Pixel overlays.
 * Uses intra-window GPU RenderEffect on workspace views plus a single HWC-friendly
 * FLAG_BLUR_BEHIND radius on the window (never stacking FLAG_DIM_BEHIND or
 * window.setBackgroundBlurRadius, which trigger SurfaceFlinger reconfiguration flashes
 * on wallpaper-backed launcher windows).
 */
class BlurEngine(
    private val activity: Activity,
    private vararg val workspaceTargets: View
) {
    private var lastRadius = -1f
    private var lastWindowBlurPx = -1
    private var lastNotifiedProgress = 0f
    private var enabled = true
    private var blurFlagApplied = false
    private var progressListener: ((Float) -> Unit)? = null

    fun setProgressListener(listener: ((Float) -> Unit)?) {
        progressListener = listener
    }

    fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
        if (!enabled) clear()
    }

    fun setProgress(progress: Float) {
        if (!enabled) {
            clear()
            return
        }
        val clamped = progress.coerceIn(0f, 1f)
        if (clamped <= 0.01f) {
            clear()
            return
        }

        if (clamped != lastNotifiedProgress) {
            lastNotifiedProgress = clamped
            progressListener?.invoke(clamped)
        }

        val radiusPx = clamped * MAX_BLUR_RADIUS_PX
        if (lastRadius < 0f ||
            kotlin.math.abs(radiusPx - lastRadius) >= 1.5f ||
            (radiusPx >= MAX_BLUR_RADIUS_PX - 0.1f && lastRadius < MAX_BLUR_RADIUS_PX)
        ) {
            val snappedRadius = if (radiusPx >= MAX_BLUR_RADIUS_PX - 0.1f) MAX_BLUR_RADIUS_PX else radiusPx
            lastRadius = snappedRadius
            val effect = RenderEffect.createBlurEffect(snappedRadius, snappedRadius, Shader.TileMode.CLAMP)
            workspaceTargets.forEach { it.setRenderEffect(effect) }
        }

        val winBlurPx = (clamped * MAX_WINDOW_BLUR_PX).toInt()
        if (lastWindowBlurPx < 0 ||
            kotlin.math.abs(winBlurPx - lastWindowBlurPx) >= 2 ||
            (winBlurPx == MAX_WINDOW_BLUR_PX && lastWindowBlurPx != MAX_WINDOW_BLUR_PX) ||
            (winBlurPx == 0 && lastWindowBlurPx != 0)
        ) {
            lastWindowBlurPx = winBlurPx
            val wm = activity.getSystemService(WindowManager::class.java)
            val crossWindowEnabled = wm != null && wm.isCrossWindowBlurEnabled
            if (crossWindowEnabled && winBlurPx > 0) {
                runCatching {
                    val window = activity.window
                    val lp = window.attributes
                    lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                    lp.blurBehindRadius = winBlurPx
                    window.attributes = lp
                    blurFlagApplied = true
                }
            } else if (blurFlagApplied) {
                runCatching {
                    val window = activity.window
                    val lp = window.attributes
                    lp.blurBehindRadius = 0
                    lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                    window.attributes = lp
                    blurFlagApplied = false
                }
            }
        }
    }

    fun clear() {
        if (lastNotifiedProgress != 0f) {
            lastNotifiedProgress = 0f
            progressListener?.invoke(0f)
        }
        if (lastRadius == 0f && lastWindowBlurPx == 0 && !blurFlagApplied) return
        lastRadius = 0f
        lastWindowBlurPx = 0
        workspaceTargets.forEach { it.setRenderEffect(null) }
        if (blurFlagApplied) {
            runCatching {
                val window = activity.window
                val lp = window.attributes
                lp.blurBehindRadius = 0
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                window.attributes = lp
                blurFlagApplied = false
            }
        }
    }

    private companion object {
        const val MAX_BLUR_RADIUS_PX = 36f
        const val MAX_WINDOW_BLUR_PX = 48
    }
}
