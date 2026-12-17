package com.orbit.launcher.core

import android.app.Activity
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.WindowManager

/**
 * Hardware blur engine for Pixel overlays.
 * Strictly clears RenderEffect, background blur radius, and FLAG_BLUR_BEHIND when idle or paused
 * so Quickstep Recents renders its own live wallpaper blur cleanly instead of darkening.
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
    private var windowBgPrepared = false
    private var progressListener: ((Float) -> Unit)? = null
    private val transparentDrawable = ColorDrawable(Color.TRANSPARENT)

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
            kotlin.math.abs(radiusPx - lastRadius) >= 2.0f ||
            (radiusPx >= MAX_BLUR_RADIUS_PX - 0.1f && lastRadius < MAX_BLUR_RADIUS_PX)
        ) {
            val snappedRadius = if (radiusPx >= MAX_BLUR_RADIUS_PX - 0.1f) MAX_BLUR_RADIUS_PX else radiusPx
            lastRadius = snappedRadius
            val effect = RenderEffect.createBlurEffect(snappedRadius, snappedRadius, Shader.TileMode.CLAMP)
            workspaceTargets.forEach { it.setRenderEffect(effect) }
        }

        val winBlurPx = (clamped * MAX_WINDOW_BLUR_PX).toInt()
        if (lastWindowBlurPx < 0 ||
            kotlin.math.abs(winBlurPx - lastWindowBlurPx) >= 6 ||
            (winBlurPx == MAX_WINDOW_BLUR_PX && lastWindowBlurPx != MAX_WINDOW_BLUR_PX) ||
            (winBlurPx == 0 && lastWindowBlurPx != 0)
        ) {
            lastWindowBlurPx = winBlurPx
            val wm = activity.getSystemService(WindowManager::class.java)
            if (wm != null && wm.isCrossWindowBlurEnabled) {
                runCatching {
                    val window = activity.window
                    if (!windowBgPrepared) {
                        window.setBackgroundDrawable(transparentDrawable)
                        windowBgPrepared = true
                    }
                    window.setBackgroundBlurRadius(winBlurPx)
                    val lp = window.attributes
                    lp.flags = lp.flags or
                        WindowManager.LayoutParams.FLAG_BLUR_BEHIND or
                        WindowManager.LayoutParams.FLAG_DIM_BEHIND
                    lp.blurBehindRadius = winBlurPx
                    lp.dimAmount = clamped * 0.14f
                    window.attributes = lp
                    blurFlagApplied = true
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
        runCatching {
            val window = activity.window
            window.setBackgroundBlurRadius(0)
            val lp = window.attributes
            lp.blurBehindRadius = 0
            lp.dimAmount = 0f
            lp.flags = lp.flags and
                WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv() and
                WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
            window.attributes = lp
            blurFlagApplied = false
        }
    }

    private companion object {
        const val MAX_BLUR_RADIUS_PX = 40f
        const val MAX_WINDOW_BLUR_PX = 140
    }
}
